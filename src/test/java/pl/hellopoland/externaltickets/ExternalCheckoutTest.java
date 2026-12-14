package pl.hellopoland.externaltickets;

import jakarta.enterprise.inject.Instance;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import pl.hellopoland.exception.conflict.ConflictingException;
import org.junit.Test;
import pl.hellopoland.bo.Order;
import pl.hellopoland.bo.OrderEntry;
import pl.hellopoland.service.OrderService;
import pl.hellopoland.tpay.dto.TransactionCreated;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.*;
import static pl.hellopoland.externaltickets.ExternalCheckout.State;

public class ExternalCheckoutTest {
  @Test
  public void sharedPurchaseChildWaitsWithoutOpeningAnotherTpayTransaction() {
    var adapter = new Adapter("BILEDO"); adapter.status = ExternalTicketAdapter.State.ACCEPTED;
    var work = checkout(State.OPEN_PAYMENT, "BILEDO"); work.providerTotal = new BigDecimal("9.00");
    var worker = new ExternalCheckoutWorker(); worker.adapters = registry(adapter);
    var transitions = new Transitions() { @Override public boolean belongsToPurchase(long id) { return true; } };
    worker.transactions = transitions;
    worker.orders = new OrderService() {
      @Override public TransactionCreated openPaymentForExternalOrder(long id, boolean trial) { throw new AssertionError("Only the parent may open payment"); }
    };
    worker.process(work);
    assertEquals(State.AWAITING_PAYMENT, work.state); assertEquals(0, transitions.payments);
    assertEquals(0, adapter.settlements);
  }

  @Test
  public void anotherProviderFollowsItsOwnPathAndPaymentWaitsForAcceptance() {
    var biledo = new Adapter("BILEDO");
    var other = new Adapter("OTHER_PROVIDER");
    var registry = registry(biledo, other, new Adapter("HELLOTICKET"));
    var worker = new ExternalCheckoutWorker();
    var transitions = new Transitions();
    worker.transactions = transitions;
    worker.adapters = registry;
    worker.orders = new OrderService() {
      @Override
      public TransactionCreated openPaymentForExternalOrder(long id, boolean trial) {
        assertTrue(trial);
        var response = new TransactionCreated();
        response.transactionId = "transaction";
        response.title = "test";
        response.transactionPaymentUrl = "https://example.test/payment";
        return response;
      }
    };
    var work = checkout(State.QUOTE, "OTHER_PROVIDER");

    worker.process(work);
    assertEquals(State.RESERVE, work.state);
    worker.process(work);
    assertEquals(State.WAITING_RESERVATION, work.state);
    worker.process(work);
    assertEquals(State.WAITING_RESERVATION, work.state);
    assertEquals(0, transitions.payments);

    other.status = ExternalTicketAdapter.State.ACCEPTED;
    worker.process(work);
    assertEquals(State.OPEN_PAYMENT, work.state);
    worker.process(work);
    assertEquals(State.AWAITING_PAYMENT, work.state);
    assertEquals(1, transitions.payments);

    work.state = State.PAID;
    worker.process(work);
    assertEquals(State.WAITING_TICKETS, work.state);
    worker.process(work);
    assertEquals(1, other.settlements);
    other.status = ExternalTicketAdapter.State.PAID;
    worker.process(work);
    worker.process(work);
    assertEquals(State.ISSUED, work.state);
    assertEquals("0000123456789012", transitions.tickets.getFirst().accessCode());
    assertEquals(0, biledo.reservations);
    assertEquals(1, other.reservations);
    assertTrue(registry.find("HELLOTICKET").isEmpty());
    assertTrue(registry.find("UNCONFIGURED").isEmpty());
  }

  @Test
  public void callbackIsIdempotentAndDoesNotAdvanceUnderpayment() {
    var checkout = checkout(State.AWAITING_PAYMENT, "OTHER_PROVIDER");
    var order = new Order();
    order.setTicketProviderCode("OTHER_PROVIDER");
    var service = persistence(order, checkout, new OrderEntry(), new ArrayList<>());
    assertTrue(service.paymentNotification(order, true, Map.of("tr_amount", "12.00", "tr_paid", "12")));
    assertEquals(State.PAID, checkout.state);
    Instant paid = checkout.paidAt;
    assertTrue(service.paymentNotification(order, true, Map.of("tr_amount", "12", "tr_paid", "12.00")));
    assertEquals(State.PAID, checkout.state);
    assertEquals(paid, checkout.paidAt);

    var underpaid = checkout(State.AWAITING_PAYMENT, "OTHER_PROVIDER");
    service = persistence(order, underpaid, new OrderEntry(), new ArrayList<>());
    assertTrue(service.paymentNotification(order, true, Map.of("tr_amount", "12.00", "tr_paid", "11.00")));
    assertEquals(State.REVIEW, underpaid.state);
    assertEquals(Integer.valueOf(1100), underpaid.paidMinor);
  }

  @Test
  public void latePaymentAndRefundRequireReview() {
    var order = new Order();
    order.setTicketProviderCode("OTHER_PROVIDER");
    var late = checkout(State.AWAITING_PAYMENT, "OTHER_PROVIDER");
    late.reservationExpiresAt = Instant.now().minusSeconds(1);
    var service = persistence(order, late, new OrderEntry(), new ArrayList<>());
    assertTrue(service.paymentNotification(order, true, Map.of("tr_amount", "12", "tr_paid", "12")));
    assertEquals(State.REVIEW, late.state);
    var issued = checkout(State.ISSUED, "OTHER_PROVIDER");
    var entry = new OrderEntry();
    entry.setNumbers(new ArrayList<>(List.of("0000123456789012")));
    service = persistence(order, issued, entry, new ArrayList<>());
    assertTrue(service.paymentNotification(order, false, Map.of()));
    assertEquals(State.REVIEW, issued.state);
    assertEquals(Order.Status.PROBLEM, order.getStatus());
    assertEquals("CHARGEBACK", issued.reviewReason);
    assertTrue(entry.getNumbers().isEmpty());
  }

  @Test
  public void reconciliationRetrievesPaidTicketsWithoutPlacingOrSettlingAnotherOrder() {
    var paid = new Adapter("BILEDO");
    paid.status = ExternalTicketAdapter.State.PAID;
    var work = checkout(State.REVIEW, "BILEDO");
    work.providerTotal = new BigDecimal("9.00");
    var transitions = new Transitions() {
      @Override public ExternalCheckout claimReconciliation(String hash) { return work; }
    };
    var worker = new ExternalCheckoutWorker();
    worker.transactions = transitions;
    worker.adapters = registry(paid);

    worker.reconcile("order-hash");

    assertEquals(State.ISSUED, work.state);
    assertEquals(1, transitions.tickets.size());
    assertEquals(0, paid.reservations);
    assertEquals(0, paid.settlements);
  }

  @Test
  public void reconciliationRequiresProviderPaymentConfirmation() {
    var unpaid = new Adapter("BILEDO");
    unpaid.status = ExternalTicketAdapter.State.ACCEPTED;
    var work = checkout(State.REVIEW, "BILEDO");
    work.providerTotal = new BigDecimal("9.00");
    var transitions = new Transitions() {
      @Override public ExternalCheckout claimReconciliation(String hash) { return work; }
      @Override public void fail(ExternalCheckout checkout, String reason) { checkout.reviewReason = reason; }
    };
    var worker = new ExternalCheckoutWorker();
    worker.transactions = transitions;
    worker.adapters = registry(unpaid);

    worker.reconcile("order-hash");

    assertEquals(State.REVIEW, work.state);
    assertEquals("PROVIDER_PAYMENT_UNCONFIRMED", work.reviewReason);
    assertNull(transitions.tickets);
    assertEquals(0, unpaid.reservations);
    assertEquals(0, unpaid.settlements);
  }

  @Test
  public void onlyFirstReservationCheckIsAccelerated() {
    var current = checkout(State.RESERVE, "BILEDO");
    current.processing = true;
    var service = persistence(new Order(), current, new OrderEntry(), new ArrayList<>());
    service.complete(current, State.WAITING_RESERVATION, null, "ref", null, null, null);
    assertEquals(State.WAITING_RESERVATION, current.state);
    assertEquals(current.updatedAt.plusSeconds(1), current.nextCheckAt);
    var reserved = current.updatedAt;
    current.processing = true;
    var before = Instant.now();
    service.complete(current, State.WAITING_RESERVATION, null, null, null, null, null);
    assertFalse(current.processing);
    assertEquals(reserved, current.updatedAt);
    assertFalse(current.nextCheckAt.isBefore(before.plusSeconds(10)));
    assertFalse(current.nextCheckAt.isAfter(Instant.now().plusSeconds(10)));
  }

  @Test
  public void staleWorkerCannotCompleteAnotherLease() {
    var work = checkout(State.FETCH_TICKETS, "BILEDO");
    var current = checkout(State.FETCH_TICKETS, "BILEDO");
    work.nextCheckAt = Instant.now().minusSeconds(5);
    current.nextCheckAt = Instant.now().plusSeconds(60);
    var inserted = new ArrayList<ExternalIssuedTicket>();
    var service = persistence(new Order(), current, new OrderEntry(), inserted);
    service.complete(work, State.ISSUED, null, null, null, null,
        List.of(new ExternalTicketAdapter.IssuedTicket("id", "0000123456789012")));
    assertEquals(State.FETCH_TICKETS, current.state);
    assertTrue(inserted.isEmpty());
  }

  @Test
  public void outdatedAvailabilityMustBeRefreshedBeforeCheckout() {
    var option = new ExternalTicketOption();
    option.syncStatus = "AVAILABLE";
    var now = Instant.now();
    assertFalse(option.hasCurrentAvailability(now));
    option.syncedAt = now.minusSeconds(601);
    assertFalse(option.hasCurrentAvailability(now));
    option.syncedAt = now.minusSeconds(299);
    assertTrue(option.hasCurrentAvailability(now));
    option.syncStatus = "ERROR";
    assertFalse(option.hasCurrentAvailability(now));
  }

  @Test
  public void recoveryRejectsChargebackUnderpaymentAndUnknownLegacyReview() {
    var checkout = checkout(State.REVIEW, "BILEDO");
    checkout.processing = false;
    checkout.providerOrderRef = "provider-order";
    checkout.paidAt = Instant.now();
    checkout.paidMinor = checkout.retailTotalMinor;
    var order = new Order();
    order.setTicketProviderCode("BILEDO");
    var service = persistence(order, checkout, new OrderEntry(), new ArrayList<>());
    for (String reason : new String[]{null, "CHARGEBACK", "PAYMENT_AMOUNT_MISMATCH"}) {
      checkout.reviewReason = reason;
      assertReconciliationRejected(service);
    }
    checkout.reviewReason = "PROVIDER_ERROR_FETCH_TICKETS";
    checkout.paidMinor = checkout.retailTotalMinor - 1;
    assertReconciliationRejected(service);
    checkout.paidMinor = checkout.retailTotalMinor;
    assertSame(checkout, service.claimReconciliation("hash"));
    assertTrue(checkout.processing);
    assertReconciliationRejected(service);
  }

  @Test
  public void reversedPaymentNotificationsKeepChargebackBlocked() {
    var order = new Order();
    order.setTicketProviderCode("BILEDO");
    var checkout = checkout(State.AWAITING_PAYMENT, "BILEDO");
    var service = persistence(order, checkout, new OrderEntry(), new ArrayList<>());
    assertTrue(service.paymentNotification(order, false, Map.of()));
    assertTrue(service.paymentNotification(order, true, Map.of("tr_amount", "12", "tr_paid", "12")));
    assertEquals(State.REVIEW, checkout.state);
    assertEquals("CHARGEBACK", checkout.reviewReason);
    assertEquals(Integer.valueOf(1200), checkout.paidMinor);
    assertReconciliationRejected(service);
  }

  @Test
  public void refundNotificationDoesNotInterruptAnAlreadyConfirmedTicketRefund() {
    var order = new Order();
    order.setTicketProviderCode("BILEDO");
    var checkout = checkout(State.REFUND_PENDING, "BILEDO");
    var service = persistence(order, checkout, new OrderEntry(), new ArrayList<>());
    assertTrue(service.paymentNotification(order, false, Map.of()));
    assertEquals(State.REFUND_PENDING, checkout.state);
    assertNull(checkout.reviewReason);
  }

  private void assertReconciliationRejected(ExternalCheckoutTransactions service) {
    try {
      service.claimReconciliation("hash");
      fail("Recovery must reject an unverified payment or an active recovery");
    } catch (ConflictingException expected) {
      assertNotNull(expected.getMessage());
    }
  }

  @Test
  public void seatsAndExactRegulationVersionsMustMatchTheDisplayedPurchase() {
    var selection = new ExternalTicketSelection();
    selection.numbered = true;
    var details = new ExternalTicketAdapter.PurchaseDetails(1, 2,
        List.of(new ExternalTicketAdapter.Seat("seat", "Rząd 1, miejsce 2")),
        List.of(new ExternalTicketAdapter.Regulation("rule", "version", "Regulamin", "Treść", null)));
    var purchase = new ExternalPurchaseData(List.of("seat"), Map.of("rule", "version"));
    ExternalCheckoutTransactions.validatePurchase(selection, 1, purchase, details);
    assertEquals(purchase, ExternalPurchaseData.fromJson(purchase.json()));
    try {
      ExternalCheckoutTransactions.validatePurchase(selection, 1,
          new ExternalPurchaseData(List.of("other-seat"), Map.of("rule", "version")), details);
      fail("A different seat must not be reserved");
    } catch (ConflictingException expected) {
      assertNotNull(expected.getMessage());
    }
    try {
      ExternalCheckoutTransactions.validatePurchase(selection, 1,
          new ExternalPurchaseData(List.of("seat"), Map.of("rule", "old-version")), details);
      fail("Changed rules require new customer acceptance");
    } catch (ConflictingException expected) {
      assertNotNull(expected.getMessage());
    }
  }

  @Test
  public void registrationKeepsProviderAndOriginalCodeAndDoesNotRepeatCompletedWork() {
    var work = checkout(State.FETCH_TICKETS, "OTHER_PROVIDER");
    var current = checkout(State.FETCH_TICKETS, "OTHER_PROVIDER");
    var order = new Order();
    var entry = new OrderEntry();
    var inserted = new ArrayList<ExternalIssuedTicket>();
    var service = persistence(order, current, entry, inserted);
    var tickets = List.of(new ExternalTicketAdapter.IssuedTicket("external-id", "0000123456789012"));

    service.complete(work, State.ISSUED, null, null, null, null, tickets);
    service.complete(work, State.ISSUED, null, null, null, null, tickets);

    assertEquals(State.ISSUED, current.state);
    assertEquals(Order.Status.CONFIRMED, order.getStatus());
    assertEquals(List.of("0000123456789012"), entry.getNumbers());
    assertEquals(1, inserted.size());
    assertEquals("OTHER_PROVIDER", inserted.getFirst().providerCode);
    assertEquals("sandbox", inserted.getFirst().environment);
    assertEquals("external-id", inserted.getFirst().ticketRef);
  }

  @SuppressWarnings("unchecked")
  private ExternalTicketAdapters registry(ExternalTicketAdapter... values) {
    var registry = new ExternalTicketAdapters();
    registry.adapters = (Instance<ExternalTicketAdapter>) Proxy.newProxyInstance(
        Instance.class.getClassLoader(), new Class<?>[]{Instance.class},
        (proxy, method, args) -> List.of(values).iterator());
    return registry;
  }

  private ExternalCheckout checkout(State state, String provider) {
    var checkout = new ExternalCheckout();
    checkout.orderId = 10L;
    checkout.orderEntryId = 20L;
    checkout.selection = new ExternalTicketSelection();
    checkout.selection.providerCode = provider;
    checkout.selection.environment = "sandbox";
    checkout.state = state;
    checkout.processing = true;
    checkout.updatedAt = Instant.now();
    checkout.reservationExpiresAt = Instant.now().plusSeconds(900);
    checkout.quantity = 1;
    checkout.retailTotalMinor = 1200;
    return checkout;
  }

  private ExternalCheckoutTransactions persistence(Order order, ExternalCheckout checkout,
      OrderEntry entry, List<ExternalIssuedTicket> inserted) {
    class Database extends ExternalCheckoutTransactions {
      void install() {
        em = (EntityManager) Proxy.newProxyInstance(EntityManager.class.getClassLoader(),
            new Class<?>[]{EntityManager.class}, (proxy, method, args) -> {
              if (method.getName().equals("createQuery")) {
                return Proxy.newProxyInstance(TypedQuery.class.getClassLoader(),
                    new Class<?>[]{TypedQuery.class}, (query, operation, values) ->
                        operation.getName().equals("getResultList") ? List.of(order) : query);
              }
              if (method.getName().equals("persist")) {
                inserted.add((ExternalIssuedTicket) args[0]);
                return null;
              }
              if (method.getName().equals("find")) {
                if (args[0] == Order.class) return order;
                if (args[0] == ExternalCheckout.class) return checkout;
                if (args[0] == OrderEntry.class) return entry;
              }
              throw new AssertionError(method);
            });
      }
    }
    var service = new Database();
    service.install();
    return service;
  }

  private static class Transitions extends ExternalCheckoutTransactions {
    @Override public boolean belongsToPurchase(long id) { return false; }
    int payments;
    List<ExternalTicketAdapter.IssuedTicket> tickets;

    @Override
    public void complete(ExternalCheckout work, State next, BigDecimal cost, String reference,
        Instant expires, TransactionCreated payment, List<ExternalTicketAdapter.IssuedTicket> issued) {
      if (payment != null) payments++;
      if (cost != null) work.providerTotal = cost;
      if (reference != null) work.providerOrderRef = reference;
      if (expires != null) work.reservationExpiresAt = expires;
      if (issued != null) tickets = issued;
      work.state = next;
    }
  }

  private static class Adapter implements ExternalTicketAdapter {
    final String code;
    int reservations;
    int settlements;
    State status = State.WAITING;

    Adapter(String code) { this.code = code; }

    @Override public String providerCode() { return code; }
    @Override public boolean canRead(String environment) { return true; }
    @Override public boolean canSell(String environment) { return true; }
    @Override public Optional<BigDecimal> quote(ExternalTicketSelection selection, int quantity) {
      return Optional.of(new BigDecimal("9.00"));
    }
    @Override public String reserve(ExternalTicketSelection selection, int quantity, BigDecimal total) {
      reservations++;
      return "reservation";
    }
    @Override public Reservation inspect(String reference) {
      return new Reservation(status, Instant.now().plusSeconds(900), new BigDecimal("9.00"));
    }
    @Override public void settle(String reference) {
      settlements++;
      status = State.SETTLING;
    }
    @Override public List<IssuedTicket> fetchTickets(String reference, ExternalTicketSelection selection) {
      return List.of(new IssuedTicket("external-id", "0000123456789012"));
    }
  }
}
