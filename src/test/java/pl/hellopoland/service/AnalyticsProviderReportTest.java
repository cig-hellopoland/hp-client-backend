package pl.hellopoland.service;

import org.junit.Before;
import org.junit.Test;
import pl.hellopoland.bo.*;
import pl.hellopoland.exception.badrequest.BadRequestException;
import pl.hellopoland.rest.dto.HelpdeskSalesRowORO;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.Assert.*;

public class AnalyticsProviderReportTest {
  private final Partner own = new Partner();
  private final Partner other = new Partner();
  private final User user = new User();
  private final Map<Long, SalesProviderData.Details> metadata = new HashMap<>();
  private final List<OrderEntry> entries = new ArrayList<>();
  private Collection<Long> requested;
  private AnalyticsService service;

  @Before public void setup() {
    own.setId(1L); other.setId(2L);
    user.setRoles(new User(UserRole.Role.ADMIN).getRoles());
    service = new AnalyticsService() { @Override public User getLoggedUser() { return user; } };
    service.orderService = new OrderService() {
      @Override public List<OrderEntry> getOrdersInDateRange(Date from, Date to, Partner partner) { return entries; }
    };
    service.salesPurchases = new SalesPurchaseData() {
      @Override public Map<Long,Details> details(Collection<Long> ids) { return Map.of(); }
    };
    service.salesProviders = new SalesProviderData() {
      @Override public List<Provider> providers() { return List.of(new Provider("HELLOTICKET", "HelloTicket"),
          new Provider("BILEDO", "Biledo"), new Provider("NEXT", "Trzeci dostawca")); }
      @Override public Map<Long, Details> details(Collection<Long> ids) { requested = ids; return metadata; }
    };
    entries.add(entry(11, "BILEDO", own, Order.Status.CONFIRMED, 2));
    entries.add(entry(12, "BILEDO", own, Order.Status.NEW, 1));
    entries.add(entry(13, "BILEDO", own, Order.Status.CANCELLED, 1));
    entries.add(entry(14, "NEXT", other, Order.Status.CONFIRMED, 1));
    entries.add(entry(15, null, own, Order.Status.CONFIRMED, 1));
    metadata.put(11L, details("BILEDO", "sandbox", "ISSUED", 2, 1, 0));
    metadata.put(12L, details("BILEDO", "sandbox", "AWAITING_PAYMENT", 0, 0, 0));
    metadata.put(13L, details("BILEDO", "sandbox", "REFUNDED", 1, 1, 1));
    metadata.put(14L, details("NEXT", "production", "ISSUED", 1, 0, 0));
  }

  @Test public void filtersPurchaseProviderAndEnvironmentAndDistinguishesIssuedSalesFromUnpaidPurchases() {
    var all = sales("BILEDO", "sandbox", false);
    assertEquals(List.of(11L, 12L, 13L), all.stream().map(row -> row.orderEntryId).toList());
    var issued = sales("BILEDO", "sandbox", true);
    assertEquals(List.of(11L, 13L), issued.stream().map(row -> row.orderEntryId).toList());
    var row = issued.getFirst();
    assertEquals("Biledo", row.ticketProviderName); assertEquals("source-order", row.providerOrderRef);
    assertEquals(Integer.valueOf(2), row.ticketQuantity);
    assertEquals(Integer.valueOf(3000), row.entryValue);
    assertEquals("20.00", row.providerOrderValue);
    assertEquals(Integer.valueOf(2), row.issuedTicketQuantity);
    assertEquals(Integer.valueOf(1), row.providerCancelledTicketQuantity);
    assertEquals(Integer.valueOf(0), row.refundedTicketQuantity);
    assertEquals(Integer.valueOf(1500), issued.getLast().refundedValue);
    assertEquals(14L, sales("NEXT", "production", true).getFirst().orderEntryId.longValue());
    assertTrue(sales("BILEDO", "production", false).isEmpty());
  }

  @Test public void historicalOrdersDoNotChangeProviderWhenTheCurrentOfferHasAnotherProvider() {
    var legacy = entries.getLast();
    legacy.getDateEntry().getSightEntry().getSightEvent().setTicketProviderCode("BILEDO");
    var row = sales("HELLOTICKET", "unknown", true).getFirst();
    assertEquals(15L, row.orderEntryId.longValue()); assertEquals("HelloTicket", row.ticketProviderName);
    assertNull(row.providerEnvironment); assertNull(row.issuedTicketQuantity);
    // A restored external checkout is a purchase snapshot, even when the old order marker is absent.
    metadata.put(15L, details("NEXT", "sandbox", "ISSUED", 1, 0, 0));
    assertEquals(15L, sales("NEXT", "sandbox", true).getFirst().orderEntryId.longValue());
  }

  @Test public void inconsistentProviderSnapshotIsVisibleForReviewButNotCountedAsIssued() {
    metadata.put(11L, details("NEXT", "sandbox", "ISSUED", 2, 0, 0));
    var mismatch = sales("BILEDO", null, false).getFirst();
    assertEquals("PROVIDER_MISMATCH", mismatch.providerState);
    assertNull(mismatch.issuedTicketQuantity); assertNull(mismatch.providerOrderRef);
    assertEquals(List.of(13L), sales("BILEDO", null, true).stream().map(row -> row.orderEntryId).toList());
  }

  @Test public void providerMetadataAndRowsRespectTheExistingPartnerAndHelpdeskScope() {
    user.setRoles(new User(UserRole.Role.HELPDESK_SUPPORT).getRoles());
    user.setAllowedHelpdeskPartners(Set.of(own));
    var rows = sales(null, null, false);
    assertEquals(List.of(11L, 12L, 13L, 15L), rows.stream().map(row -> row.orderEntryId).toList());
    assertEquals(List.of(11L, 12L, 13L, 15L), requested);
    assertTrue(service.getSales(new Date(), new Date(), 2L, "NEXT", null, false).isEmpty());
    assertTrue(requested.isEmpty());
  }

  @Test public void unknownFiltersAreRejectedInsteadOfReturningAllSales() {
    for (String[] filter : new String[][]{{"NOT_REGISTERED", null}, {null, "bad environment"}}) {
      try { sales(filter[0], filter[1], false); fail("Invalid filter"); }
      catch (BadRequestException expected) { /* no report with silently ignored filters */ }
    }
  }

  private List<HelpdeskSalesRowORO> sales(String code, String env, boolean issued) {
    return service.getSales(new Date(), new Date(), null, code, env, issued);
  }
  private SalesProviderData.Details details(String code, String env, String state, int issued, int cancelled, int refunded) {
    return new SalesProviderData.Details(code, env, "source-order", state, new BigDecimal("20.00"),
        issued, cancelled, refunded, refunded * 1500);
  }
  private OrderEntry entry(long id, String provider, Partner partner, Order.Status status, int quantity) {
    var sight = new Sight(); sight.setId(100L + partner.getId()); sight.setPartner(partner);
    var offer = new SightEvent(); offer.setName("Wystawa"); offer.setPartner(partner); offer.setSight(sight);
    var order = new Order(); order.setId(id); order.setStatus(status); order.setTicketProviderCode(provider);
    var se = new OrderSightEntry(); se.setOrder(order); se.setSightEvent(offer);
    var de = new OrderDateEntry(); de.setSightEntry(se); de.setDate(new Date());
    var entry = new OrderEntry(); entry.setId(id); entry.setDateEntry(de); entry.setName("Normalny");
    entry.setUnitPrice(1500); entry.setQuantity(quantity);
    de.setEntries(List.of(entry)); se.setEntries(List.of(de)); order.setEntries(List.of(se)); return entry;
  }
}
