package pl.hellopoland.service.timer;

import jakarta.persistence.*;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.Assume;
import org.junit.Test;
import pl.hellopoland.bo.Order;
import pl.hellopoland.bo.Portal;

import java.sql.DriverManager;
import java.time.Instant;
import java.util.*;

import static org.junit.Assert.assertEquals;

/** Run the startup query against a local, isolated PostgreSQL schema. No HT or SMTP client. */
public class StartupP24OrdersConfirmationTest {
  @Test public void startupOnlyAuditsLegacyHtAndCollectsAllIncompleteOrders() throws Exception {
    String url = System.getenv("HP_CATALOG_TEST_JDBC");
    Assume.assumeTrue(url != null && url.startsWith("jdbc:postgresql://127.0.0.1:"));
    String schema = "test_ht_startup_" + UUID.randomUUID().toString().replace("-", "");
    try (var connection = DriverManager.getConnection(url); var sql = connection.createStatement()) {
      sql.execute("create schema " + schema);
      try {
        sql.execute("set search_path to " + schema);
        sql.execute("""
            create table orders(id bigint primary key, status text, date timestamp,
              ticketProviderCode text, purchaseId uuid);
            create table sights(id bigint primary key, order_id bigint, sightEvent_id bigint);
            create table events(id bigint primary key, portal_id bigint);
            create table portals(id bigint primary key, type text);
            create table dates(id bigint primary key, sight_id bigint, deleted boolean);
            create table entries(id bigint primary key, day_id bigint, quantity int);
            create table codes(entry_id bigint, code text);
            insert into portals values(1,'HELLOTICKET_CLOUD_1');
            insert into events values(1,1);
            insert into orders select i,'CONFIRMED','2026-12-14 08:00:00','HELLOTICKET',null
              from generate_series(1,16) i;
            update orders set ticketProviderCode=null where id=2;
            update orders set ticketProviderCode='BILEDO' where id=3;
            update orders set purchaseId=gen_random_uuid() where id=4;
            update orders set status='CANCELLED' where id=5;
            update orders set date='2026-12-14 03:59:59' where id=6;
            update orders set date='2026-12-14 04:00:00' where id=7;
            update orders set date='2026-12-14 09:00:00' where id=8;
            insert into sights select id,id,case when id=9 then null else 1 end from orders;
            insert into dates select id,id,id=10 from orders where id<>16;
            insert into entries select id,id,case when id in (11,12) then 2 else 1 end
              from dates where id<>15;
            insert into entries values(17,2,1),(18,1,1);
            insert into codes values(1,'sold'),(18,'also sold'),(11,'one of two'),
              (12,'twice'),(12,'twice'),(13,'  '),(14,'one'),(14,'extra');
            """);
        var format = new org.hibernate.type.format.FormatMapper() {
          public <T> T fromString(CharSequence value, org.hibernate.type.descriptor.java.JavaType<T> type,
              org.hibernate.type.descriptor.WrapperOptions options) { throw new UnsupportedOperationException(); }
          public <T> String toString(T value, org.hibernate.type.descriptor.java.JavaType<T> type,
              org.hibernate.type.descriptor.WrapperOptions options) { throw new UnsupportedOperationException(); }
        };
        var registry = new StandardServiceRegistryBuilder()
            .applySetting("hibernate.connection.url", url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema)
            .applySetting("hibernate.type.json_format_mapper", format)
            .applySetting("hibernate.type.xml_format_mapper", format)
            .applySetting("hibernate.jdbc.time_zone", "UTC")
            .applySetting("hibernate.generate_statistics", true)
            .applySetting("hibernate.hbm2ddl.auto", "none").build();
        try (var factory = new MetadataSources(registry).addAnnotatedClass(AuditOrder.class)
            .addAnnotatedClass(Sight.class).addAnnotatedClass(Event.class).addAnnotatedClass(Channel.class)
            .addAnnotatedClass(Day.class).addAnnotatedClass(Line.class).buildMetadata().buildSessionFactory();
             var session = factory.openSession()) {
          var startup = new StartupP24OrdersConfirmation();
          startup.em = session;
          var now = Instant.parse("2026-12-14T09:00:00Z");
          var expected = List.of(2L, 7L, 11L, 12L, 13L, 14L, 15L, 16L);
          assertEquals(expected, startup.ordersToReview(now));
          assertEquals(expected, startup.ordersToReview(now));
          assertEquals(2, factory.getStatistics().getPrepareStatementCount());
          assertEquals(0, factory.getStatistics().getEntityLoadCount());
        } finally {
          StandardServiceRegistryBuilder.destroy(registry);
        }
      } finally {
        sql.execute("drop schema " + schema + " cascade");
      }
    }
  }

  @Entity(name="Order") @Table(name="orders") public static class AuditOrder {
    @Id Long id;
    @Enumerated(EnumType.STRING) Order.Status status;
    @Temporal(TemporalType.TIMESTAMP) Date date;
    String ticketProviderCode;
    UUID purchaseId;
    @OneToMany @JoinColumn(name="order_id") List<Sight> entries;
  }
  @Entity @Table(name="sights") public static class Sight {
    @Id Long id;
    @ManyToOne Event sightEvent;
    @OneToMany @JoinColumn(name="sight_id") List<Day> entries;
  }
  @Entity @Table(name="events") public static class Event {
    @Id Long id;
    @ManyToOne Channel portal;
  }
  @Entity @Table(name="portals") public static class Channel {
    @Id Long id;
    @Enumerated(EnumType.STRING) Portal.Type type;
  }
  @Entity @Table(name="dates") public static class Day {
    @Id Long id;
    boolean deleted;
    @OneToMany @JoinColumn(name="day_id") List<Line> entries;
  }
  @Entity @Table(name="entries") public static class Line {
    @Id Long id;
    int quantity;
    @ElementCollection @CollectionTable(name="codes", joinColumns=@JoinColumn(name="entry_id"))
    @Column(name="code") List<String> numbers;
  }
}
