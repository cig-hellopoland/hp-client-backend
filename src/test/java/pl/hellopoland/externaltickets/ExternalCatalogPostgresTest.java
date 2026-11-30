package pl.hellopoland.externaltickets;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.persistence.TypedQuery;
import org.junit.Test;
import org.junit.Assume;
import pl.hellopoland.bo.Partner;
import pl.hellopoland.bo.Sight;
import pl.hellopoland.exception.conflict.ConflictingException;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import static org.junit.Assert.*;

/** Optional local PostgreSQL check: a disposable schema only, never a remote database. */
public class ExternalCatalogPostgresTest {
  @Test
  public void nativeMatchingAndConcurrentImportsUseTheSameCurrentCandidateList() throws Exception {
    String url = System.getenv("HP_CATALOG_TEST_JDBC");
    Assume.assumeTrue(url != null && url.startsWith("jdbc:postgresql://127.0.0.1:"));
    String schema = "test_external_catalog_" + UUID.randomUUID().toString().replace("-", "");
    try (var admin = DriverManager.getConnection(url)) {
      admin.createStatement().execute("create schema " + schema);
      try (var first = connection(url, schema); var second = connection(url, schema)) {
        first.createStatement().execute("""
            create table address(id bigint primary key, city text, street text);
            create table partner(id bigserial primary key,name text,email text,taxnumber text,address_id bigint,blocked boolean default false);
            create table sight(id bigint primary key,name text,city text,street text,partner_id bigint,active boolean,blocked boolean);
            create table sightevent(id bigint primary key,name text,ticket_provider_code text,active boolean,blocked boolean,published boolean,sight_id bigint);
            create table external_partner_link(provider_code text,environment text,partner_ref text,partner_id bigint,primary key(provider_code,environment,partner_ref));
            create table external_venue_link(provider_code text,environment text,partner_ref text,venue_ref text,sight_id bigint,primary key(provider_code,environment,partner_ref,venue_ref));
            create table external_ticket_option(offer_id bigint,provider_code text,environment text,partner_ref text,event_ref text,venue_ref text);
            create table external_offer_link(offer_id bigint unique,provider_code text,environment text,partner_ref text,event_ref text,venue_ref text,primary key(provider_code,environment,partner_ref,event_ref,venue_ref));
            insert into partner(id,name,email,taxnumber) values(100,'Muzeum Łodzi','muzeum@example.test','521-000-00-00'),(101,'Inny partner','inny@example.test',null);
            insert into external_partner_link values('BILEDO','sandbox','museum',100);
            insert into sight values(22,'Muzeum Łodzi','Łódź','Plac 1',100,true,false),(23,'Muzeum Łodzi','Łódź','Plac 1',101,true,false);
            insert into sight values(24,'Sala kameralna','Gdańsk','Inna 2',100,true,false),(25,'Sala kameralna','Gdańsk','Inna 2',101,true,false);
            insert into sight select value,'Muzeum Łodzi','Łódź','Plac 1',101,true,false from generate_series(1000,1060) value;
            insert into sightevent values(1,'Wystawa','HELLOTICKET',true,false,true,22),(2,'Wystawa','BILEDO',true,false,false,22),(3,'Wystawa','BILEDO',true,false,false,22);
            insert into external_ticket_option values(3,'BILEDO','production','museum','other','venue');
            """);
        first.commit();
        var conflicts = conflicts(first);
        assertEquals(100, conflicts.partners("BILEDO", "sandbox", "new", "Muzeum Lodzi", null, null).candidates().getFirst().id());
        assertEquals(100, conflicts.partners("BILEDO", "sandbox", "new", "Nieznana nazwa", null, "5210000000").candidates().getFirst().id());
        var venues = conflicts.venues("BILEDO", "sandbox", "museum", "venue", "Muzeum Lodzi", "Lodz", "Plac 1", null);
        assertEquals(List.of(22L), venues.candidates().stream().map(ExternalCatalogConflicts.Candidate::id).toList());
        assertTrue(venues.candidates().getFirst().selectable());
        assertFalse("Other partners cannot fill the 50-result page", venues.more());
        var venueSearch = conflicts.venues("BILEDO", "sandbox", "museum", "venue", "Muzeum Lodzi", "Lodz", "Plac 1", "kameralna");
        assertEquals(Set.of(22L, 24L), new HashSet<>(venueSearch.candidates().stream().map(ExternalCatalogConflicts.Candidate::id).toList()));
        first.createStatement().execute("insert into external_venue_link values('BILEDO','sandbox','museum','wrong-owner',23)");
        first.commit();
        try {
          conflicts.venues("BILEDO", "sandbox", "museum", "wrong-owner", "Muzeum Lodzi", "Lodz", "Plac 1", null);
          fail("A previously mapped venue of another owner must block import");
        } catch (ConflictingException expected) { first.rollback(); }
        var selection = new ExternalTicketSelection("BILEDO", "sandbox", "museum", "event", "venue", null, null, null, null);
        var offers = conflicts.offers(22, "Wystawa", selection, null);
        assertFalse(offers.candidates().stream().filter(row -> row.id() == 1).findFirst().orElseThrow().selectable());
        assertTrue(offers.candidates().stream().filter(row -> row.id() == 2).findFirst().orElseThrow().selectable());
        assertFalse(offers.candidates().stream().filter(row -> row.id() == 3).findFirst().orElseThrow().selectable());
        first.commit();
        var partnerLinks = links(first, conflicts);
        assertEquals(Long.valueOf(100), partnerLinks.partner("BILEDO", "sandbox", "reuse", 100L, "Nowa nazwa", null, null).id());
        first.commit();
        try {
          partnerLinks.partner("BILEDO", "sandbox", "reuse", 101L, "Nowa nazwa", null, null);
          fail("An existing source binding cannot be reassigned");
        } catch (ConflictingException expected) { first.rollback(); }
        var emailReview = conflicts.partners("BILEDO", "sandbox", "duplicate-email", "Inna nazwa", "MUZEUM@example.test", null);
        try {
          partnerLinks.partner("BILEDO", "sandbox", "duplicate-email", null, "Inna nazwa", "MUZEUM@example.test", emailReview.reviewToken());
          fail("An explicit new-record decision cannot bypass the exact email conflict");
        } catch (ConflictingException expected) { first.rollback(); }
        try {
          partnerLinks.venue("BILEDO", "sandbox", "museum", "new-venue", 23L, "Muzeum", "Łódź", "Plac 1", null);
          fail("An object owned by a different partner cannot be attached");
        } catch (ConflictingException expected) { first.rollback(); }

        var secondConflicts = conflicts(second);
        String firstReview = conflicts.partners("BILEDO", "sandbox", "first", "Wspólne nowe muzeum", "a@example.test", null).reviewToken();
        String secondReview = secondConflicts.partners("BILEDO", "sandbox", "second", "Wspólne nowe muzeum", "b@example.test", null).reviewToken();
        var firstLinks = links(first, conflicts);
        var saved = firstLinks.partner("BILEDO", "sandbox", "first", null, "Wspólne nowe muzeum", "a@example.test", firstReview);
        // The first transaction still owns the real PostgreSQL advisory lock.
        var started = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
          var other = executor.submit(() -> {
            started.countDown();
            try {
              links(second, secondConflicts).partner("BILEDO", "sandbox", "second", null,
                  "Wspólne nowe muzeum", "b@example.test", secondReview);
              return false;
            } catch (ConflictingException expected) { return true; }
            finally { second.rollback(); }
          });
          assertTrue(started.await(5, TimeUnit.SECONDS));
          try { other.get(150, TimeUnit.MILLISECONDS); fail("The second import must wait for the first transaction"); }
          catch (TimeoutException expected) { /* blocked by the database lock */ }
          first.commit();
          assertTrue("The old review must be rejected after the concurrent commit", other.get(5, TimeUnit.SECONDS));
        }
        var repeated = firstLinks.partner("BILEDO", "sandbox", "first", null, "Wspólne nowe muzeum", "a@example.test", firstReview);
        assertEquals(saved.id(), repeated.id());
        first.commit();
        try (var result = first.createStatement().executeQuery("select count(*) from partner where name='Wspólne nowe muzeum'")) {
          result.next();
          assertEquals(1, result.getInt(1));
        }
      } finally { admin.createStatement().execute("drop schema " + schema + " cascade"); }
    }
  }

  private Connection connection(String url, String schema) throws SQLException {
    var connection = DriverManager.getConnection(url);
    connection.createStatement().execute("set search_path to " + schema);
    connection.setAutoCommit(false);
    return connection;
  }

  private ExternalCatalogConflicts conflicts(Connection connection) {
    var service = new ExternalCatalogConflicts();
    service.em = entityManager(connection);
    return service;
  }

  private ExternalCatalogLinks links(Connection connection, ExternalCatalogConflicts conflicts) {
    var service = new ExternalCatalogLinks();
    service.em = entityManager(connection);
    service.conflicts = conflicts;
    return service;
  }

  // A small JPA boundary executes the production native SQL against PostgreSQL without an application server.
  private EntityManager entityManager(Connection connection) {
    return (EntityManager) Proxy.newProxyInstance(EntityManager.class.getClassLoader(), new Class<?>[]{EntityManager.class},
        (proxy, method, args) -> switch (method.getName()) {
          case "createNativeQuery" -> query(connection, (String) args[0], Query.class);
          case "createQuery" -> query(connection, "select id from partner where lower(email)=lower(:email)", TypedQuery.class);
          case "flush" -> null;
          case "persist" -> {
            var partner = (Partner) args[0];
            try (var statement = connection.prepareStatement("insert into partner(name,email) values (?,?) returning id")) {
              statement.setString(1, partner.getName()); statement.setString(2, partner.getEmail());
              try (var row = statement.executeQuery()) { row.next(); partner.setId(row.getLong(1)); }
            }
            yield null;
          }
          case "find" -> {
            if (args[0] == Sight.class) {
              try (var statement = connection.prepareStatement("select id,partner_id,active,blocked from sight where id=?")) {
                statement.setObject(1, args[1]);
                try (var row = statement.executeQuery()) {
                  if (!row.next()) yield null;
                  var sight = new Sight(); sight.setId(row.getLong(1));
                  var partner = new Partner(); partner.setId(row.getLong(2)); sight.setPartner(partner);
                  sight.setActive(row.getBoolean(3)); sight.setBlocked(row.getBoolean(4));
                  yield sight;
                }
              }
            }
            assertEquals(Partner.class, args[0]);
            try (var statement = connection.prepareStatement("select id,name,email,blocked from partner where id=?")) {
              statement.setObject(1, args[1]);
              try (var row = statement.executeQuery()) {
                if (!row.next()) yield null;
                var partner = new Partner(); partner.setId(row.getLong(1)); partner.setName(row.getString(2));
                partner.setEmail(row.getString(3)); partner.setBlocked(row.getBoolean(4));
                yield partner;
              }
            }
          }
          default -> throw new AssertionError(method);
        });
  }

  private Object query(Connection connection, String sql, Class<?> type) {
    var parameters = new HashMap<String, Object>();
    int[] maximum = {0};
    return Proxy.newProxyInstance(Query.class.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
      if (method.getName().equals("setParameter")) { parameters.put((String) args[0], args[1]); return proxy; }
      if (method.getName().equals("setMaxResults")) { maximum[0] = (Integer) args[0]; return proxy; }
      var matcher = Pattern.compile(":([A-Za-z][A-Za-z0-9]*)").matcher(sql);
      var ordered = new ArrayList<String>();
      while (matcher.find()) ordered.add(matcher.group(1));
      String prepared = sql.replaceAll(":[A-Za-z][A-Za-z0-9]*", "?") + (maximum[0] == 0 ? "" : " limit " + maximum[0]);
      try (var statement = connection.prepareStatement(prepared)) {
        for (int i = 0; i < ordered.size(); i++) statement.setObject(i + 1, parameters.get(ordered.get(i)));
        if (method.getName().equals("executeUpdate")) return statement.executeUpdate();
        try (var result = statement.executeQuery()) {
          var rows = new ArrayList<Object>();
          int columns = result.getMetaData().getColumnCount();
          while (result.next()) {
            if (columns == 1) rows.add(result.getObject(1));
            else {
              var row = new Object[columns]; for (int i = 0; i < columns; i++) row[i] = result.getObject(i + 1);
              rows.add(row);
            }
          }
          return method.getName().equals("getSingleResult") ? rows.getFirst() : rows;
        }
      }
    });
  }
}
