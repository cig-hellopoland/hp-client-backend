package pl.hellopoland.service;

import jakarta.persistence.*;
import org.junit.Assume;
import org.junit.Test;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.LongStream;
import static org.junit.Assert.*;

public class SalesProviderDataTest {
  @Test public void countsRealTicketsAndCompletedRefundsWithoutMultiplyingRowsOrMixingProviders() throws Exception {
    String url = System.getenv("HP_CATALOG_TEST_JDBC");
    Assume.assumeTrue(url != null && url.startsWith("jdbc:postgresql://127.0.0.1:"));
    String schema = "test_sales_providers_" + UUID.randomUUID().toString().replace("-", "");
    try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement()) {
      statement.execute("create schema " + schema);
      try {
        statement.execute("set search_path to " + schema);
        statement.execute("""
            create table ticket_provider(code text,display_name text);
            insert into ticket_provider values('BILEDO','Biledo'),('NEXT','Trzeci dostawca');
            create table external_ticket_checkout(order_id bigint,order_entry_id bigint,provider_code text,
              environment text,provider_order_ref text,state text,provider_total numeric(16,2));
            insert into external_ticket_checkout values(1,11,'BILEDO','sandbox','ref-1','ISSUED',20.00),
              (2,12,'BILEDO','sandbox','ref-2','AWAITING_PAYMENT',10.00),
              (3,13,'NEXT','production','ref-3','REFUNDED',9.99),(4,999,'BILEDO','sandbox','private','ISSUED',50.00);
            create table external_issued_ticket(order_id bigint,provider_code text,environment text,ticket_ref text,provider_status text);
            insert into external_issued_ticket values(1,'BILEDO','sandbox','a','refund_confirmed'),
              (1,'BILEDO','sandbox','b','sold'),(1,'BILEDO','production','a','refund_confirmed'),
              (3,'NEXT','production','b','refund_confirmed'),(4,'BILEDO','sandbox','hidden','sold');
            create table external_ticket_refund(order_id bigint,provider_code text,environment text,ticket_ref text,state text,amount_minor integer);
            insert into external_ticket_refund values(1,'BILEDO','sandbox','a','REFUNDED',1500),
              (1,'BILEDO','sandbox','b','TPAY_PENDING',1500),(1,'BILEDO','production','a','REFUNDED',9999),
              (3,'NEXT','production','b','REFUNDED',1000);
            """);
        var data = new SalesProviderData();
        data.em = manager((sql, params) -> {
          var matcher = Pattern.compile(":([a-z]+)").matcher(sql);
          var prepared = new StringBuffer(); var values = new ArrayList<Object>();
          while (matcher.find()) {
            Object parameter = params.get(matcher.group(1));
            if (parameter instanceof Collection<?> list) {
              matcher.appendReplacement(prepared, String.join(",", Collections.nCopies(list.size(), "?")));
              values.addAll(list);
            } else { matcher.appendReplacement(prepared, "?"); values.add(parameter); }
          }
          matcher.appendTail(prepared);
          try (var query = connection.prepareStatement(prepared.toString())) {
            for (int i = 0; i < values.size(); i++) query.setObject(i + 1, values.get(i));
            var rows = new ArrayList<Object[]>();
            try (var rs = query.executeQuery()) {
              while (rs.next()) {
                var row = new Object[rs.getMetaData().getColumnCount()];
                for (int i = 0; i < row.length; i++) row[i] = rs.getObject(i + 1);
                rows.add(row);
              }
            }
            return rows;
          }
        });
        assertEquals(List.of(new SalesProviderData.Provider("BILEDO", "Biledo"),
            new SalesProviderData.Provider("NEXT", "Trzeci dostawca")), data.providers());
        var rows = data.details(List.of(11L, 12L, 13L));
        assertEquals(Set.of(11L, 12L, 13L), rows.keySet());
        assertEquals(new BigDecimal("20.00"), rows.get(11L).cost());
        assertEquals(2, rows.get(11L).issued()); assertEquals(1, rows.get(11L).cancelled());
        assertEquals(1, rows.get(11L).refunded()); assertEquals(1500, rows.get(11L).refundedMinor());
        assertEquals(0, rows.get(12L).issued()); assertEquals(0, rows.get(12L).refunded());
        assertEquals("NEXT", rows.get(13L).code()); assertEquals(1000, rows.get(13L).refundedMinor());
      } finally { statement.execute("drop schema " + schema + " cascade"); }
    }
  }

  @Test public void batchesOnlyVisibleEntryIdsAndSkipsEmptyInput() {
    var batches = new ArrayList<List<Long>>();
    var data = new SalesProviderData();
    data.em = manager((sql, params) -> {
      @SuppressWarnings("unchecked") List<Long> ids = (List<Long>) params.get("ids");
      batches.add(List.copyOf(ids)); return List.of();
    });
    assertTrue(data.details(List.of()).isEmpty()); assertTrue(batches.isEmpty());
    var ids = new ArrayList<Long>(LongStream.rangeClosed(1, 501).boxed().toList());
    ids.add(1L); ids.add(null);
    data.details(ids);
    assertEquals(2, batches.size()); assertEquals(500, batches.getFirst().size());
    assertEquals(List.of(501L), batches.getLast());
  }

  private interface Reader { List<Object[]> read(String sql, Map<String, Object> parameters) throws Exception; }
  private EntityManager manager(Reader reader) {
    return (EntityManager) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{EntityManager.class},
        (proxy, method, args) -> {
          String sql = (String) args[0]; var params = new HashMap<String, Object>();
          return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Query.class},
              (query, operation, values) -> {
                if (operation.getName().equals("setParameter")) { params.put((String) values[0], values[1]); return query; }
                if (operation.getName().equals("getResultList")) return reader.read(sql, params);
                throw new AssertionError(operation);
              });
        });
  }
}
