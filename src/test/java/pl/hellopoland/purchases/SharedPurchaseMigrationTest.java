package pl.hellopoland.purchases;

import org.junit.Assume;
import org.junit.Test;
import java.nio.file.*;
import java.sql.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import static org.junit.Assert.*;

public class SharedPurchaseMigrationTest {
  @Test public void rerunnableMigrationKeepsLegacyOrdersAndEnforcesPurchaseIdentity() throws Exception {
    String url = System.getenv("HP_CATALOG_TEST_JDBC");
    Assume.assumeTrue(url != null && url.startsWith("jdbc:postgresql://127.0.0.1:"));
    String schema = "test_shared_purchase_" + UUID.randomUUID().toString().replace("-", "");
    try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement()) {
      statement.execute("create schema " + schema);
      try {
        statement.execute("set search_path to " + schema);
        statement.execute("create table orders(id bigint primary key); insert into orders values(1),(2);") ;
        statement.execute("create table ticket_provider(code varchar(48) primary key); insert into ticket_provider values('HELLOTICKET'),('BILEDO');");
        String sql = Files.readString(Path.of("src/main/resources/sql/add_shared_purchase.sql"))
            .replace("SET LOCAL search_path TO public", "SET LOCAL search_path TO " + schema);
        statement.execute(sql); statement.execute(sql);
        try (var rows = statement.executeQuery("select count(*) from orders where purchase_id is null")) {
          rows.next(); assertEquals(2, rows.getInt(1));
        }
        UUID id = UUID.randomUUID(), key = UUID.randomUUID();
        statement.execute("insert into shared_purchase(id,request_key,fingerprint,details_json,state,total_minor,created_at,next_check_at) values('"
            + id + "','" + key + "','fixture','{}','PREPARING',3100,now(),now())");
        statement.execute("update orders set purchase_id='" + id + "'");
        statement.execute("insert into shared_purchase_part values(1,'" + id + "','HELLOTICKET',2000,'HT_READY',now()),(2,'"
            + id + "','BILEDO',1100,'EXTERNAL',now())");
        try (var rows = statement.executeQuery("select sum(total_minor) from shared_purchase_part")) {
          rows.next(); assertEquals(3100, rows.getInt(1));
        }
        try {
          statement.execute("insert into shared_purchase select '" + UUID.randomUUID() + "',request_key,fingerprint,user_id,details_json,state,total_minor,payment_id,payment_statement,payment_url,payment_deadline,paid_at,paid_minor,payment_accepted,review_reason,created_at,next_check_at,processing from shared_purchase");
          fail("Request key must be unique");
        } catch (SQLException expected) { assertEquals("23505", expected.getSQLState()); }
        Instant lease = Instant.now().plusSeconds(120).truncatedTo(ChronoUnit.MICROS);
        try (var save = connection.prepareStatement("update shared_purchase set next_check_at=? where id=?")) {
          save.setTimestamp(1,Timestamp.from(lease)); save.setObject(2,id); save.executeUpdate();
        }
        try (var rows = statement.executeQuery("select next_check_at from shared_purchase")) {
          rows.next(); assertEquals(lease,rows.getTimestamp(1).toInstant());
        }
        // A second worker cannot acquire the parent lock during a committed payment allocation.
        connection.setAutoCommit(false);
        statement.execute("select id from shared_purchase for update");
        try (var other = DriverManager.getConnection(url); var second = other.createStatement()) {
          second.execute("set lock_timeout = '150ms'");
          try { second.execute("select id from " + schema + ".shared_purchase for update"); fail("Concurrent worker must wait"); }
          catch (SQLException expected) { assertEquals("55P03",expected.getSQLState()); }
        }
        connection.rollback(); connection.setAutoCommit(true);
      } finally {
        if (!connection.getAutoCommit()) connection.rollback();
        connection.setAutoCommit(true);
        statement.execute("drop schema " + schema + " cascade");
      }
    }
  }
}
