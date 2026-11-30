package pl.hellopoland.externaltickets;

import org.junit.Assume;
import org.junit.Test;
import java.nio.file.*;
import java.sql.*;
import java.util.UUID;
import static org.junit.Assert.*;

public class ExternalOfferCatalogMigrationTest {
  @Test public void backfillsDistinctIdentitiesAndCanRunTwice() throws Exception { migration(false, false); }
  @Test public void ambiguousHistoricMappingAbortsTheWholeMigration() throws Exception { migration(true, false); }
  @Test public void oneOfferCannotReferToTwoDifferentEvents() throws Exception { migration(true, true); }

  private void migration(boolean ambiguous, boolean sharedOffer) throws Exception {
    String url = System.getenv("HP_CATALOG_TEST_JDBC");
    Assume.assumeTrue(url != null && url.startsWith("jdbc:postgresql://127.0.0.1:"));
    String schema = "test_offer_links_" + UUID.randomUUID().toString().replace("-", "");
    try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement()) {
      statement.execute("create schema " + schema);
      try {
        statement.execute("set search_path to " + schema);
        statement.execute("""
            create table ticket_provider(code varchar(48) primary key);
            insert into ticket_provider values('BILEDO'),('NEXT');
            create table sightevent(id bigint primary key,ticket_provider_code text);
            insert into sightevent values(1,'BILEDO'),(2,'BILEDO'),(3,'NEXT');
            create table external_ticket_option(offer_id bigint,provider_code text,environment text,
              partner_ref text,event_ref text,venue_ref text);
            insert into external_ticket_option values(1,'BILEDO','sandbox','p','e','v'),
              (1,'BILEDO','sandbox','p','e','v'),(3,'NEXT','production','p','e',null);
            """);
        if (ambiguous) statement.execute(sharedOffer
            ? "insert into external_ticket_option values(1,'BILEDO','sandbox','p','other','v')"
            : "insert into external_ticket_option values(2,'BILEDO','sandbox','p','e','v')");
        String sql = Files.readString(Path.of("src/main/resources/sql/add_external_offer_catalog_links.sql"));
        if (ambiguous) {
          try { statement.execute(sql); fail("Ambiguous source identity must not choose an arbitrary offer"); }
          catch (SQLException expected) { statement.execute("rollback"); }
          try (var rows = statement.executeQuery("select to_regclass('external_offer_link')")) {
            rows.next(); assertNull(rows.getString(1));
          }
        } else {
          statement.execute(sql); statement.execute(sql);
          try (var rows = statement.executeQuery("select count(*) from external_offer_link")) {
            rows.next(); assertEquals(2, rows.getInt(1));
          }
          try (var rows = statement.executeQuery("select venue_ref from external_offer_link where offer_id=3")) {
            rows.next(); assertEquals("", rows.getString(1));
          }
        }
      } finally { statement.execute("rollback"); statement.execute("drop schema " + schema + " cascade"); }
    }
  }
}
