package pl.hellopoland.externaltickets;

import jakarta.json.*;
import jakarta.persistence.*;
import org.junit.Assume;
import org.junit.Test;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;
import static org.junit.Assert.*;

public class ExternalCatalogStatusPostgresTest {
  @Test public void realQueriesSeparateProvidersEnvironmentsParentsAndVenuesAndIncludeEmptyOffers() throws Exception {
    String url = System.getenv("HP_CATALOG_TEST_JDBC");
    Assume.assumeTrue(url != null && url.startsWith("jdbc:postgresql://127.0.0.1:"));
    String schema = "test_catalog_status_" + UUID.randomUUID().toString().replace("-", "");
    try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement()) {
      statement.execute("create schema " + schema);
      try {
        statement.execute("set search_path to " + schema);
        statement.execute("""
            create table partner(id bigint primary key,name text,blocked boolean);
            insert into partner values(1,'Muzeum HP',false),(2,'Inny partner',false);
            create table sight(id bigint primary key,name text,partner_id bigint,active boolean,blocked boolean);
            insert into sight values(10,'Sala A HP',1,true,false),(11,'Sala B HP',1,true,false),(12,'Cudza sala',2,true,false);
            create table sightevent(id bigint primary key,name text,sight_id bigint,ticket_provider_code text,active boolean,blocked boolean);
            insert into sightevent values(20,'Pusta oferta',10,'BILEDO',true,false),
              (21,'Stary wariant',11,'BILEDO',true,false),(22,'Inny dostawca',10,'NEXT',true,false),
              (23,'Inny partner',12,'BILEDO',true,false),(24,'Wyłączona',10,'BILEDO',false,false),
              (25,'Produkcja',10,'BILEDO',true,false);
            create table external_partner_link(provider_code text,environment text,partner_ref text,partner_id bigint);
            insert into external_partner_link values('BILEDO','sandbox','museum',1),('BILEDO','production','museum',2),('NEXT','sandbox','museum',2);
            create table external_venue_link(provider_code text,environment text,partner_ref text,venue_ref text,sight_id bigint);
            insert into external_venue_link values('BILEDO','sandbox','museum','a',10),('BILEDO','sandbox','museum','b',11),
              ('BILEDO','sandbox','museum','bad',12),('BILEDO','sandbox','another','a',12);
            create table external_offer_link(provider_code text,environment text,partner_ref text,event_ref text,venue_ref text,offer_id bigint);
            insert into external_offer_link values('BILEDO','sandbox','museum','exhibit','a',20),
              ('NEXT','sandbox','museum','exhibit','a',22),('BILEDO','production','museum','exhibit','a',25),
              ('BILEDO','sandbox','museum','bad-parent','bad',23),('BILEDO','sandbox','museum','off','a',24);
            create table external_ticket_option(provider_code text,environment text,partner_ref text,event_ref text,venue_ref text,offer_id bigint);
            insert into external_ticket_option values('BILEDO','sandbox','museum','exhibit','b',21),
              ('BILEDO','sandbox','museum','exhibit','b',21),('BILEDO','sandbox','museum','exhibit','a',20);
            """);
        var status = new ExternalCatalogStatus();
        status.em = entityManager(connection);
        var partner = first(status.annotate(page("museum", "new"), "partners", "BILEDO", "sandbox", null));
        assertEquals(1, partner.getJsonArray("hpLinks").getJsonObject(0).getInt("id"));
        var venues = status.annotate(page("a", "bad"), "venues", "BILEDO", "sandbox", "museum").getJsonArray("items");
        assertFalse(venues.getJsonObject(0).getJsonArray("hpLinks").getJsonObject(0).getBoolean("requiresReview"));
        assertTrue(venues.getJsonObject(1).getJsonArray("hpLinks").getJsonObject(0).getBoolean("requiresReview"));
        var events = status.annotate(page("exhibit", "bad-parent", "off", "new"), "offers", "BILEDO", "sandbox", "museum").getJsonArray("items");
        var linked = events.getJsonObject(0).getJsonArray("hpLinks");
        assertEquals(2, linked.size()); // Canonical and duplicate legacy options collapse into one binding.
        assertEquals(20, linked.getJsonObject(0).getInt("id"));
        assertEquals("a", linked.getJsonObject(0).getString("venueRef"));
        assertEquals(21, linked.getJsonObject(1).getInt("id"));
        assertFalse(linked.getJsonObject(0).getBoolean("requiresReview"));
        assertFalse(linked.getJsonObject(1).getBoolean("requiresReview"));
        assertTrue(events.getJsonObject(1).getJsonArray("hpLinks").getJsonObject(0).getBoolean("requiresReview"));
        assertTrue(events.getJsonObject(2).getJsonArray("hpLinks").getJsonObject(0).getBoolean("requiresReview"));
        assertTrue(events.getJsonObject(3).getJsonArray("hpLinks").isEmpty());
        assertTrue(first(status.annotate(page("exhibit"), "offers", "BILEDO", "sandbox", "another")).getJsonArray("hpLinks").isEmpty());
        assertEquals(22, first(status.annotate(page("exhibit"), "offers", "NEXT", "sandbox", "museum"))
            .getJsonArray("hpLinks").getJsonObject(0).getInt("id"));
      } finally { statement.execute("drop schema " + schema + " cascade"); }
    }
  }
  private JsonObject first(JsonObject page) { return page.getJsonArray("items").getJsonObject(0); }
  private JsonObject page(String... refs) {
    var items = Json.createArrayBuilder();
    for (var ref : refs) items.add(Json.createObjectBuilder().add("uuid", ref));
    return Json.createObjectBuilder().add("items", items).build();
  }
  private EntityManager entityManager(Connection connection) {
    return (EntityManager) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{EntityManager.class},
        (proxy, method, args) -> {
          String sql = (String) args[0]; var params = new HashMap<String, Object>();
          return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Query.class}, (query, operation, values) -> {
            if (operation.getName().equals("setParameter")) { params.put((String) values[0], values[1]); return query; }
            var pattern = Pattern.compile(":([a-z]+)").matcher(sql);
            var names = new ArrayList<String>(); var replacements = new StringBuffer();
            while (pattern.find()) {
              var value = params.get(pattern.group(1));
              if (value instanceof Collection<?> collection) {
                pattern.appendReplacement(replacements, String.join(",", Collections.nCopies(collection.size(), "?")));
                for (var element : collection) names.add(element.toString());
              } else { pattern.appendReplacement(replacements, "?"); names.add(value.toString()); }
            }
            pattern.appendTail(replacements);
            try (var read = connection.prepareStatement(replacements.toString())) {
              for (int i = 0; i < names.size(); i++) read.setString(i + 1, names.get(i));
              var rows = new ArrayList<Object[]>();
              try (var result = read.executeQuery()) {
                while (result.next()) rows.add(new Object[]{result.getString(1), result.getLong(2), result.getString(3), result.getString(4), result.getObject(5)});
              }
              return rows;
            }
          });
        });
  }
}
