package pl.hellopoland.service;

import org.junit.*;
import pl.hellopoland.exception.conflict.ConflictingException;
import java.sql.*;
import java.util.*;
import static org.junit.Assert.*;

public class TicketCopyLookupTest {
  @FunctionalInterface interface Operation { void run() throws Exception; }
  private static void conflict(Operation op) throws Exception {
    try { op.run(); fail("Expected a conflict"); }
    catch (ConflictingException expected) { assertNotNull(expected.getMessage()); }
  }
  private static final String PARENT = "77777777-abcd-1234-a123-333333333333";

  private static TicketCopyLookup.Request input(String value) {
    var r = new TicketCopyLookup.Request(); r.reference = value; return r;
  }

  private static List<TicketCopyLookup.Match> search(Connection db, String key) throws Exception {
    String value = TicketCopyLookup.reference(input(key));
    try (var q = db.prepareStatement(TicketCopyLookup.SQL.replace(":ref", "?").replace(":number", "?"))) {
      q.setString(1, value); q.setLong(2, TicketCopyLookup.number(value));
      List<Object[]> rows = new ArrayList<>();
      try (var r = q.executeQuery()) {
        while (r.next()) rows.add(new Object[]{r.getLong(1), r.getString(2), r.getString(3),
            r.getString(4), r.getBoolean(5), r.getBoolean(6)});
      }
      return TicketCopyLookup.matches(rows);
    }
  }

  @Test public void postgresFindsBothProvidersAndChecksSelectionAgain() throws Exception {
    String url = System.getenv("HP_CATALOG_TEST_JDBC");
    Assume.assumeTrue(url != null && url.startsWith("jdbc:postgresql://127.0.0.1:"));
    try (var db = DriverManager.getConnection(url); var st = db.createStatement()) {
      st.execute("""
          create temporary table orders(id bigint, hash text, purchase_id uuid, ticket_provider_code text,
            status text, tpaypaymentid text, tpaypaymentstatement text);
          create temporary table shared_purchase(id uuid, payment_id text, payment_statement text);
          create temporary table external_ticket_checkout(order_id bigint, state text, provider_code text, environment text, provider_order_ref text);
          create temporary table external_issued_ticket(order_id bigint, provider_status text, access_code text, provider_code text, environment text);
          insert into shared_purchase values ('PARENT','TPAY-MIX','TR-MIX');
          insert into orders values
            (3218,'legacy',null,null,'CONFIRMED','01HT','TR-HT'),
            (3220,'biledo','PARENT','BILEDO','CONFIRMED','TPAY-MIX','TR-MIX'),
            (3221,'ht','PARENT','HELLOTICKET','CONFIRMED',null,null),
            (3222,'expired',null,'BILEDO','CANCELLED',null,null),
            (3223,'other',null,'HELLOTICKET','CONFIRMED','99999999999999999999',null);
          insert into external_ticket_checkout values
            (3220,'ISSUED','BILEDO','sandbox','abcdef12-3456-4567-89ab-cdef00003220'),
            (3222,'EXPIRED','BILEDO','sandbox','Ref-3222');
          insert into external_issued_ticket values (3220,'sold','test','BILEDO','sandbox');
          """.replace("PARENT", PARENT));
      for (String ref : List.of("3218", "legacy", "01HT ", "TR-HT")) {
        assertEquals("legacy", TicketCopyLookup.selectedHash(search(db,ref),"3218"));
      }
      for (String ref : List.of("3220", "biledo")) {
        assertEquals("biledo", TicketCopyLookup.selectedHash(search(db,ref),"3220"));
      }
      String external = "abcdef12-3456-4567-89ab-cdef00003220";
      for (String ref : List.of(external, "  " + external.toUpperCase(Locale.ROOT) + " ")) {
        var matches = search(db,ref);
        assertEquals(1, matches.size());
        assertEquals("3220", matches.get(0).preview().orderId);
        assertEquals("biledo", TicketCopyLookup.selectedHash(matches, "3220"));
        conflict(() -> TicketCopyLookup.selectedHash(matches, "3221"));
      }
      assertFalse(search(db,"Ref-3222").get(0).preview().available);
      conflict(() -> search(db,"ref-3222"));
      conflict(() -> search(db,external.substring(0, 30)));
      for (String ref : List.of(PARENT.toUpperCase(Locale.ROOT), "TPAY-MIX", "TR-MIX")) {
        var list = search(db,ref);
        assertEquals(2,list.size());
        assertEquals("BILEDO", list.get(0).preview().provider);
        assertEquals("ht", TicketCopyLookup.selectedHash(list,"3221"));
        assertEquals("biledo", TicketCopyLookup.selectedHash(list,"3220"));
        conflict(() -> TicketCopyLookup.selectedHash(list,"3218"));
        conflict(() -> TicketCopyLookup.selectedHash(list,null));
      }
      assertEquals("other", TicketCopyLookup.selectedHash(search(db,"99999999999999999999"),"3223"));
      assertFalse(search(db,"3222").get(0).preview().available);
      st.execute("update external_issued_ticket set provider_status='refunded'");
      conflict(() -> TicketCopyLookup.selectedHash(search(db,PARENT),"3220"));
      conflict(() -> TicketCopyLookup.selectedHash(search(db,external),"3220"));
      st.execute("update external_ticket_checkout set provider_order_ref='TR-MIX' where order_id=3220");
      conflict(() -> search(db,"TR-MIX"));
      st.execute("update external_ticket_checkout set environment='production' where order_id=3222");
      st.execute("update external_ticket_checkout set provider_order_ref='Ref-3222'");
      conflict(() -> search(db,"Ref-3222"));
      st.execute("update orders set tpaypaymentid='3218' where id=3223");
      for (String ref : List.of("3218","%","TR-","missing","' or 1=1 --")) {
        conflict(() -> search(db,ref));
      }
    }
  }

  @Test public void rejectsEmptyAndOversizedInputsAndRestrictedAccess() throws Exception {
    for (String value : Arrays.asList(null, "   ", "a\nb", "x".repeat(256))) {
      conflict(() -> TicketCopyLookup.reference(input(value)));
    }
    conflict(() -> TicketCopyLookup.reference(null));
    var restricted = new AnalyticsService() {
      @Override public pl.hellopoland.bo.User getLoggedUser() { return null; }
    };
    conflict(() -> restricted.previewTickets(input("3220")));
    conflict(() -> restricted.selectedTicketOrder(input("3220")));
  }
}
