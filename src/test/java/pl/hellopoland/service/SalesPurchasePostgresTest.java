package pl.hellopoland.service;

import jakarta.persistence.*;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.*;
import java.lang.reflect.Proxy;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.*;
import static org.junit.Assert.*;

/** Execute the actual report HQL and native metadata lookup on an isolated local schema. */
public class SalesPurchasePostgresTest {
  @Test public void sharedPurchaseKeepsItsWholeCohortAcrossMidnightAndUsesRecordedPaymentOnce() throws Exception {
    String url=System.getenv("HP_CATALOG_TEST_JDBC");
    Assume.assumeTrue(url!=null && url.startsWith("jdbc:postgresql://127.0.0.1:"));
    String schema="test_purchase_report_"+UUID.randomUUID().toString().replace("-","");
    UUID parent=UUID.randomUUID();
    try(var connection=DriverManager.getConnection(url);var sql=connection.createStatement()){
      sql.execute("create schema "+schema);sql.execute("set search_path to "+schema);
      try{
        sql.execute("""
            create table orders(id bigint primary key,date timestamp,purchase_id uuid);
            create table shared_purchase(id uuid primary key,created_at timestamptz,total_minor int,state text,
              paid_minor int,paid_at timestamptz,payment_accepted boolean);
            create table external_ticket_checkout(order_id bigint,paid_minor int,paid_at timestamptz);
            create table shared_purchase_part(order_id bigint,purchase_id uuid,total_minor int);
            create table report_sight(id bigint primary key,order_id bigint);
            create table report_date(id bigint primary key,sight_id bigint,date timestamp);
            create table report_entry(id bigint primary key,date_id bigint);
            """);
        sql.execute("insert into shared_purchase values('"+parent+"','2026-12-09 23:59:00+00',10000,'REVIEW',10000,'2026-12-10 00:03:00+00',true)");
        sql.execute("insert into orders values(1,'2026-12-10 00:01:00','"+parent+"'),(2,'2026-12-10 00:02:00','"+parent+"'),(3,'2026-12-10 01:00:00',null),(4,'2026-12-09 10:00:00',null)");
        sql.execute("insert into shared_purchase_part values(1,'"+parent+"',6000),(2,'"+parent+"',4000)");
        sql.execute("insert into external_ticket_checkout values(2,4000,'2026-12-10 00:03:00+00')");
        sql.execute("insert into report_sight select id,id from orders; insert into report_date select id,id,'2026-12-15 09:00:00'::timestamp from orders; insert into report_entry select id,id from orders");
        // The fixture has no JSON/XML columns; avoid loading WildFly-provided format modules in a plain JVM.
        var format = new org.hibernate.type.format.FormatMapper() {
          public <T> T fromString(CharSequence value,org.hibernate.type.descriptor.java.JavaType<T> type,org.hibernate.type.descriptor.WrapperOptions options) { throw new UnsupportedOperationException(); }
          public <T> String toString(T value,org.hibernate.type.descriptor.java.JavaType<T> type,org.hibernate.type.descriptor.WrapperOptions options) { throw new UnsupportedOperationException(); }
        };
        var registry=new StandardServiceRegistryBuilder().applySetting("hibernate.connection.url",url+(url.contains("?")?"&":"?")+"currentSchema="+schema)
            .applySetting("hibernate.type.json_format_mapper",format).applySetting("hibernate.type.xml_format_mapper",format)
            .applySetting("hibernate.hbm2ddl.auto","none").applySetting("hibernate.connection.autocommit",true)
            .applySetting("hibernate.jdbc.time_zone","UTC").build();
        try(var factory=new MetadataSources(registry).addAnnotatedClass(ReportOrder.class)
            .addAnnotatedClass(ReportPurchase.class).addAnnotatedClass(ReportSight.class)
            .addAnnotatedClass(ReportDate.class).addAnnotatedClass(ReportEntry.class).buildMetadata().buildSessionFactory();
            var session=factory.openSession()){
          var captured=new String[1];var params=new HashMap<String,Object>();var orderService=new OrderService();
          orderService.em=(EntityManager)Proxy.newProxyInstance(EntityManager.class.getClassLoader(),new Class[]{EntityManager.class},(p,m,a)->{
            if(m.getName().equals("createQuery")){captured[0]=a[0].toString();return Proxy.newProxyInstance(TypedQuery.class.getClassLoader(),new Class[]{TypedQuery.class},(q,op,args)->{
              if(op.getName().equals("setParameter")){params.put(args[0].toString(),args[1]);return q;}
              if(op.getName().equals("getResultList"))return List.of();throw new AssertionError(op);
            });}throw new AssertionError(m);
          });
          var from=Date.from(Instant.parse("2026-12-09T00:00:00Z"));var to=new Date(from.getTime());
          orderService.getOrdersInDateRange(from,to,null);assertEquals(from,to);
          var query=session.createQuery(captured[0],ReportEntry.class);params.forEach(query::setParameter);
          assertEquals(Set.of(1L,2L,4L),query.getResultList().stream().map(e->e.id).collect(java.util.stream.Collectors.toSet()));
          var data=new SalesPurchaseData();data.em=session;
          var metadata=data.details(List.of(1L,2L,4L));
          assertEquals(Set.of(1L,2L,4L),metadata.keySet());
          assertEquals(parent,metadata.get(1L).purchaseId());assertEquals(Integer.valueOf(10000),metadata.get(2L).paidMinor());
          assertEquals(Integer.valueOf(4000),metadata.get(2L).partTotalMinor());
          assertNull(metadata.get(4L).purchaseId());assertNull(metadata.get(4L).paidMinor());
          assertEquals(Instant.parse("2026-12-10T00:03:00Z"),metadata.get(2L).paidAt());
        }finally{StandardServiceRegistryBuilder.destroy(registry);}
      }finally{sql.execute("drop schema "+schema+" cascade");}
    }
  }
  @Entity(name="Order") @Table(name="orders") public static class ReportOrder {
    @Id Long id; @Temporal(TemporalType.TIMESTAMP) Date date; @Column(name="purchase_id") UUID purchaseId;
  }
  @Entity(name="Purchase") @Table(name="shared_purchase") public static class ReportPurchase {
    @Id UUID id; @Column(name="created_at") Instant createdAt;
  }
  @Entity(name="ReportSight") @Table(name="report_sight") public static class ReportSight {
    @Id Long id; @ManyToOne @JoinColumn(name="order_id") ReportOrder order;
  }
  @Entity(name="ReportDate") @Table(name="report_date") public static class ReportDate {
    @Id Long id; @ManyToOne @JoinColumn(name="sight_id") ReportSight sightEntry;
    @Temporal(TemporalType.TIMESTAMP) Date date;
  }
  @Entity(name="OrderEntry") @Table(name="report_entry") public static class ReportEntry {
    @Id Long id; @ManyToOne @JoinColumn(name="date_id") ReportDate dateEntry;
  }
}
