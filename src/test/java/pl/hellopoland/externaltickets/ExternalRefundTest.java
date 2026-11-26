package pl.hellopoland.externaltickets;

import jakarta.enterprise.inject.Instance;
import org.junit.Test;
import pl.hellopoland.tpay.TPayClient;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import static org.junit.Assert.*;

public class ExternalRefundTest {
  @Test
  public void providerApprovalPrecedesTheSinglePaymentRefund() {
    var fixture = new Fixture();
    fixture.worker.process(fixture.work("REQUESTED", false, null));
    assertEquals(1, fixture.adapter.requests);
    assertEquals("PROVIDER_PENDING", fixture.transactions.state);
    fixture.worker.process(fixture.work("PROVIDER_PENDING", false, null));
    assertEquals(0, fixture.payments.requests);
    fixture.adapter.status = "refund_confirmed";
    fixture.worker.process(fixture.work("PROVIDER_PENDING", false, null));
    assertEquals("PROVIDER_CONFIRMED", fixture.transactions.state);
    assertTrue(fixture.transactions.invalidated);
    fixture.worker.process(fixture.work("PROVIDER_CONFIRMED", false, null));
    assertEquals(1, fixture.payments.requests);
    assertEquals("TPAY_PENDING", fixture.transactions.state);
    assertEquals("rf_test", fixture.transactions.paymentRef);
    fixture.payments.status = "done";
    fixture.worker.process(fixture.work("TPAY_PENDING", true, "rf_test"));
    assertEquals("REFUNDED", fixture.transactions.state);
    assertEquals(1, fixture.payments.requests);
  }

  @Test
  public void ambiguousPaymentResponseNeverResubmitsTheRefund() {
    var fixture = new Fixture();
    fixture.payments.failRequest = true;
    fixture.worker.process(fixture.work("PROVIDER_CONFIRMED", false, null));
    assertTrue(fixture.transactions.paymentAttempted);
    assertEquals("REVIEW", fixture.transactions.state);
    fixture.worker.process(fixture.work("PROVIDER_CONFIRMED", true, null));
    assertEquals(1, fixture.payments.requests);
    assertEquals("REVIEW", fixture.transactions.state);
  }

  @Test
  public void rejectedAndWrongAmountRefundsAreNotMarkedComplete() {
    var fixture = new Fixture();
    fixture.payments.status = "cancel";
    fixture.worker.process(fixture.work("TPAY_PENDING", true, "rf_test"));
    assertEquals("REVIEW", fixture.transactions.state);
    fixture.payments.status = "done";
    fixture.payments.amount = new BigDecimal("10.01");
    fixture.worker.process(fixture.work("TPAY_PENDING", true, "rf_test"));
    assertEquals("REVIEW", fixture.transactions.state);
    assertEquals(0, fixture.payments.requests);
  }

  @Test
  public void productionPaymentConfigurationStopsAllRefundWrites() {
    var fixture = new Fixture();
    fixture.payments.sandbox = false;
    fixture.worker.process(fixture.work("REQUESTED", false, null));
    assertEquals("REVIEW", fixture.transactions.state);
    assertEquals(0, fixture.adapter.requests);
    assertEquals(0, fixture.payments.requests);
  }

  @Test
  public void transientStatusReadFailuresStayQueuedWithoutAnotherRefundRequest() {
    var fixture = new Fixture();
    fixture.adapter.failRead = true;
    fixture.worker.process(fixture.work("PROVIDER_PENDING", false, null));
    assertEquals("PROVIDER_PENDING", fixture.transactions.state);
    assertEquals(0, fixture.adapter.requests);
    fixture.payments.failRead = true;
    fixture.worker.process(fixture.work("TPAY_PENDING", true, "rf_test"));
    assertEquals("TPAY_PENDING", fixture.transactions.state);
    assertEquals("rf_test", fixture.transactions.paymentRef);
    assertEquals(0, fixture.payments.requests);
  }

  private static class Fixture {
    final ExternalRefundWorker worker = new ExternalRefundWorker();
    final Transactions transactions = new Transactions();
    final Payments payments = new Payments();
    final Adapter adapter = new Adapter();

    @SuppressWarnings("unchecked")
    Fixture() {
      var registry = new ExternalTicketAdapters();
      registry.adapters = (Instance<ExternalTicketAdapter>) Proxy.newProxyInstance(Instance.class.getClassLoader(),
          new Class<?>[]{Instance.class}, (proxy, method, args) -> List.of(adapter).iterator());
      worker.transactions = transactions;
      worker.payments = payments;
      worker.adapters = registry;
    }

    ExternalRefundTransactions.Work work(String state, boolean attempted, String reference) {
      var selection = new ExternalTicketSelection("OTHER_VENDOR", "sandbox", "p", "e", "v", "t", "l", "c", Instant.now());
      return new ExternalRefundTransactions.Work(UUID.randomUUID(), state, Instant.now().plusSeconds(120),
          "supplier-order", "payment", selection, "ticket", 1000, "Odwołany termin", reference, attempted);
    }
  }

  private static class Transactions extends ExternalRefundTransactions {
    String state;
    String paymentRef;
    boolean invalidated;
    boolean paymentAttempted;
    @Override public boolean markPaymentAttempted(Work work) {
      if (paymentAttempted) return false;
      paymentAttempted = true;
      return true;
    }
    @Override public void finish(Work work, String next, String reference, boolean invalidate) {
      state = next;
      paymentRef = reference;
      invalidated |= invalidate;
    }
  }

  private static class Payments extends TPayClient {
    int requests;
    boolean sandbox = true;
    boolean failRequest;
    boolean failRead;
    String status = "pending";
    BigDecimal amount = new BigDecimal("10.00");
    @Override public boolean usesSandbox() { return sandbox; }
    @Override public List<Refund> sandboxRefunds(String transaction) {
      if (failRead) throw new IllegalStateException("Read unavailable");
      return List.of(new Refund("rf_test", status, amount, "PLN"));
    }
    @Override public Refund sandboxRefund(String transaction, BigDecimal value, Set<String> existing) {
      requests++;
      if (failRequest) throw new IllegalStateException("Response lost");
      return new Refund("rf_test", status, value, "PLN");
    }
  }

  private static class Adapter implements ExternalTicketAdapter {
    int requests;
    boolean failRead;
    String status = "refund_requested";
    @Override public String providerCode() { return "OTHER_VENDOR"; }
    @Override public boolean canRead(String env) { return true; }
    @Override public boolean canSell(String env) { return true; }
    @Override public Optional<BigDecimal> quote(ExternalTicketSelection choice, int count) { return Optional.empty(); }
    @Override public String reserve(ExternalTicketSelection choice, int count, BigDecimal cost) { throw new AssertionError(); }
    @Override public Reservation inspect(String ref) { throw new AssertionError(); }
    @Override public void settle(String ref) { throw new AssertionError(); }
    @Override public List<IssuedTicket> fetchTickets(String ref, ExternalTicketSelection choice) { throw new AssertionError(); }
    @Override public void requestRefund(String order, String ticket, String note) { requests++; }
    @Override public String ticketStatus(String order, String ticket) {
      if (failRead) throw new IllegalStateException("Read unavailable");
      return status;
    }
  }
}
