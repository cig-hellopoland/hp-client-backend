package pl.hellopoland.service;

import jakarta.annotation.security.RolesAllowed;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.persistence.TypedQuery;
import pl.hellopoland.exception.badrequest.BadRequestException;
import org.junit.Test;
import org.junit.Assume;
import pl.hellopoland.config.PartnerPagedCollectionConfig;
import pl.hellopoland.config.SightEventPagedCollectionConfig;
import pl.hellopoland.config.SightPagedCollectionConfig;

import java.lang.reflect.Proxy;
import java.util.*;
import java.sql.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import static org.junit.Assert.*;

public class CatalogProviderInfoServiceTest {
  @Test
  public void nativeQueriesReadRealPostgresTablesForAllThreeCatalogKinds() throws Exception {
    String url = System.getenv("HP_CATALOG_TEST_JDBC");
    Assume.assumeTrue(url != null && url.startsWith("jdbc:postgresql://127.0.0.1:"));
    String schema = "test_catalog_providers_" + UUID.randomUUID().toString().replace("-", "");
    try (var conn = DriverManager.getConnection(url); var sql = conn.createStatement()) {
      sql.execute("create schema " + schema);
      try {
        sql.execute("set search_path to " + schema);
        sql.execute("""
            create table partner(id bigint primary key,hptid bigint);
            create table sight(id bigint primary key,partner_id bigint);
            create table sightevent(id bigint primary key,sight_id bigint,ticket_provider_code text);
            create table ticket_provider(code text primary key,display_name text);
            create table external_partner_link(partner_id bigint,provider_code text,environment text);
            create table external_venue_link(sight_id bigint,provider_code text,environment text);
            create table external_ticket_option(offer_id bigint,provider_code text,environment text);
            create table external_offer_link(offer_id bigint,provider_code text,environment text);
            insert into partner values(1,100),(2,null);
            insert into sight values(10,1),(11,2);
            insert into sightevent values(20,10,'HELLOTICKET'),(21,10,'FUTURE'),(22,11,null);
            insert into ticket_provider values('HELLOTICKET','HelloTicket'),('BILEDO','Biledo'),('FUTURE','Nowy system');
            insert into external_partner_link values(1,'BILEDO','sandbox');
            insert into external_venue_link values(10,'BILEDO','sandbox');
            insert into external_ticket_option values(21,'FUTURE','sandbox'),(21,'FUTURE','sandbox'),(21,'FUTURE','production');
            insert into sightevent values(19,10,'FUTURE');
            insert into external_offer_link values(19,'FUTURE','sandbox-no-variants');
            """);
        for (var fixture : Map.of("partners", Set.of(1L, 2L), "sights", Set.of(10L, 11L), "offers", Set.of(19L, 20L, 21L, 22L)).entrySet()) {
          var db = new Database(fixture.getValue());
          db.nativeRead = query -> {
            @SuppressWarnings("unchecked")
            var ids = (Set<Long>) db.nativeParams.get("ids");
            String bounded = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
            try (var read = conn.createStatement(); var rs = read.executeQuery(query.replace(":ids", bounded))) {
              List<Object[]> rows = new ArrayList<>();
              while (rs.next()) rows.add(new Object[]{rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)});
              return rows;
            } catch (SQLException failure) { throw new AssertionError(failure); }
          };
          String requested = fixture.getValue().stream().map(String::valueOf).collect(Collectors.joining(","));
          var records = db.service.list(fixture.getKey(), requested);
          assertEquals(fixture.getValue().size(), records.size());
          assertTrue(records.getLast().providers().isEmpty());
          var providers = records.stream().flatMap(record -> record.providers().stream()).toList();
          assertTrue(providers.contains(new CatalogProviderInfoService.Provider("FUTURE", "Nowy system", "sandbox")));
          assertTrue(providers.contains(new CatalogProviderInfoService.Provider("FUTURE", "Nowy system", "production")));
          assertTrue(providers.contains(new CatalogProviderInfoService.Provider("FUTURE", "Nowy system", "sandbox-no-variants")));
          assertTrue(providers.contains(new CatalogProviderInfoService.Provider("HELLOTICKET", "HelloTicket", null)));
          if (!fixture.getKey().equals("offers")) assertTrue(providers.contains(new CatalogProviderInfoService.Provider("BILEDO", "Biledo", "sandbox")));
        }
      } finally { sql.execute("drop schema " + schema + " cascade"); }
    }
  }

  @Test
  public void readsDictionaryNamesAndMultipleEnvironmentsWithoutLimitingProvidersToTwo() {
    var db = new Database(Set.of(1L, 2L));
    db.rows = List.of(
        new Object[]{1L, "HELLOTICKET", "HelloTicket", null},
        new Object[]{1L, "BILEDO", "Biledo", "sandbox"},
        new Object[]{1L, "NEXT_PROVIDER", "Kolejny dostawca", "production"},
        new Object[]{1L, "NEXT_PROVIDER", "Kolejny dostawca", "sandbox"},
        new Object[]{1L, "NEXT_PROVIDER", "Kolejny dostawca", "sandbox"});
    var result = db.service.list("partners", "1,2");
    assertEquals(2, result.size());
    assertEquals(4, result.getFirst().providers().size());
    assertTrue(result.getFirst().providers().contains(new CatalogProviderInfoService.Provider("NEXT_PROVIDER", "Kolejny dostawca", "production")));
    assertTrue(result.get(1).providers().isEmpty());
    assertEquals(Set.of(1L, 2L), db.nativeParams.get("ids"));
    assertEquals(2, db.queries.size());
  }

  @Test
  public void metadataUsesTheSamePartnerScopeAndCannotReturnOtherRecords() {
    var db = new Database(Set.of(2L));
    db.rows = List.of(new Object[]{1L, "BILEDO", "Biledo", "sandbox"},
        new Object[]{2L, "BILEDO", "Biledo", "sandbox"});
    var result = db.service.list("partners", "1,2");
    assertEquals(1, result.size());
    assertEquals(2, result.getFirst().id());
    assertEquals(Set.of(1L, 2L), db.scopeParams.get("requestedIds"));
    assertEquals(Set.of(2L), db.scopeParams.get("ids"));
    assertEquals(Set.of(2L), db.nativeParams.get("ids"));
    assertTrue(db.queries.getFirst().contains("e.id in (:ids)"));
  }

  @Test
  public void noVisibleIdsMeansNoMetadataReadAndMissingRecordsAreNotAssumedLocal() {
    var db = new Database(Set.of());
    assertTrue(db.service.list("sights", "1").isEmpty());
    assertEquals(1, db.queries.size());
  }

  @Test
  public void offerScopeKeepsTheSightAliasAndSourceComesFromTheOfferSupplier() {
    var db = new Database(Set.of(1L));
    db.rows = List.<Object[]>of(new Object[]{1L, "OTHER", null, "sandbox"});
    var result = db.service.list("offers", "1");
    assertTrue(db.queries.getFirst().contains("left join e.sight s"));
    assertTrue(db.queries.getFirst().contains("s.id in (:sightIds)"));
    assertTrue(db.queries.get(1).contains("t.provider_code=o.ticket_provider_code"));
    assertEquals("OTHER", result.getFirst().providers().getFirst().name());
    assertEquals(Set.of(42L), db.scopeParams.get("sightIds"));
  }

  @Test
  public void sightScopeAndDirectVenueLinksAreIncludedWithoutInheritingTheWholePartner() {
    var db = new Database(Set.of(1L));
    db.service.list("sights", "1");
    assertTrue(db.queries.getFirst().contains("e.partner.id in (:partnerIds)"));
    assertTrue(db.queries.get(1).contains("external_venue_link"));
    assertFalse(db.queries.get(1).contains("external_partner_link"));
  }

  @Test
  public void validatesBoundedPositiveIdsAndRejectsArbitraryEntityNames() {
    assertEquals(Set.of(1L), CatalogProviderInfoService.parseIds("1,1"));
    for (String value : Arrays.asList(null, "", "0", "-1", "1,", "1) or true", "9223372036854775808")) {
      try { CatalogProviderInfoService.parseIds(value); fail("Must reject " + value); }
      catch (BadRequestException expected) { /* Invalid input never reaches a query. */ }
    }
    String batch = java.util.stream.LongStream.rangeClosed(1, 200).mapToObj(Long::toString).collect(Collectors.joining(","));
    assertEquals(200, CatalogProviderInfoService.parseIds(batch).size());
    try { CatalogProviderInfoService.parseIds(batch + ",201"); fail("Batch must be bounded"); }
    catch (BadRequestException expected) { /* expected */ }
    var db = new Database(Set.of(1L));
    try { db.service.list("User", "1"); fail("Entity names must be whitelisted"); }
    catch (BadRequestException expected) { assertTrue(db.queries.isEmpty()); }
  }

  @Test
  public void allowsTheSameReadRolesAsCatalogListsButNotPublicOrPartnerRoles() {
    var roles = Set.of(CatalogProviderInfoService.class.getAnnotation(RolesAllowed.class).value());
    assertEquals(Set.of("root", "admin", "salesman", "helpdesk_partner_manager", "helpdesk_content_manager", "helpdesk_support"), roles);
  }

  private static class Database {
    final List<String> queries = new ArrayList<>();
    final Map<String, Object> scopeParams = new HashMap<>();
    final Map<String, Object> nativeParams = new HashMap<>();
    List<Object[]> rows = List.of();
    Function<String, List<Object[]>> nativeRead = sql -> rows;
    final CatalogProviderInfoService service = new CatalogProviderInfoService();

    Database(Set<Long> visible) {
      service.access = new HelpdeskAccessService() {
        @Override public void applyPartnerScope(PartnerPagedCollectionConfig config) { config.setIds(Set.of(2L)); }
        @Override public void applySightScope(SightPagedCollectionConfig config) { config.setPartnerIds(Set.of(7L)); }
        @Override public void applySightEventScope(SightEventPagedCollectionConfig config) { config.setSightIds(Set.of(42L)); }
      };
      service.em = (EntityManager) Proxy.newProxyInstance(EntityManager.class.getClassLoader(), new Class<?>[]{EntityManager.class},
          (proxy, method, args) -> {
            if (!method.getName().equals("createQuery") && !method.getName().equals("createNativeQuery")) throw new AssertionError("Read only");
            String sql = (String) args[0];
            queries.add(sql);
            boolean nativeQuery = method.getName().equals("createNativeQuery");
            return Proxy.newProxyInstance(Query.class.getClassLoader(), new Class<?>[]{nativeQuery ? Query.class : TypedQuery.class},
                (query, operation, values) -> switch (operation.getName()) {
                  case "setParameter" -> { (nativeQuery ? nativeParams : scopeParams).put(values[0].toString(), values[1]); yield query; }
                  case "getResultList" -> nativeQuery ? nativeRead.apply(sql) : List.copyOf(visible);
                  default -> throw new AssertionError("Read only: " + operation.getName());
                });
          });
    }
  }
}
