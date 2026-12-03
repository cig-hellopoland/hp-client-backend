package pl.hellopoland.externaltickets;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.Assume;
import org.junit.Test;
import pl.hellopoland.bo.Order;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import static org.junit.Assert.*;
import static pl.hellopoland.externaltickets.ExternalCheckout.State;

/** Real JDBC timestamp round trips on an explicitly configured local database; no external calls. */
public class ExternalWorkLeasePostgresTest {
  private Connection connection() throws Exception {
    String url = System.getenv("HP_CATALOG_TEST_JDBC");
    Assume.assumeTrue(url != null && url.startsWith("jdbc:postgresql://127.0.0.1:"));
    return DriverManager.getConnection(url);
  }

  private Instant roundTrip(Connection connection, Instant value) throws Exception {
    try (var statement = connection.prepareStatement("select cast(? as timestamp(6) with time zone)")) {
      statement.setTimestamp(1, Timestamp.from(value));
      try (var row = statement.executeQuery()) {
        assertTrue(row.next());
        return row.getTimestamp(1).toInstant();
      }
    }
  }

  @Test
  public void rawNanosChangeInPostgresButNormalizedLeaseDoesNot() throws Exception {
    try (var connection = connection()) {
      var raw = Instant.parse("2026-12-03T12:42:50.123456789Z");
      assertNotEquals(raw, roundTrip(connection, raw));
      var lease = ExternalWorkLease.until(raw, Duration.ofMinutes(2));
      assertEquals(lease, roundTrip(connection, lease));
    }
  }

  @Test
  public void checkoutCanCompleteAndFailAfterClaimIsCommittedAndReloaded() throws Exception {
    try (var connection = connection()) {
      var order = new Order(); order.setId(785L);
      var current = checkout(State.QUOTE);
      var database = database(order, current, null);
      var service = new ExternalCheckoutTransactions() {{ em = database; }};
      var claimed = service.claim(order.getId());
      var work = checkout(claimed.state);
      work.nextCheckAt = claimed.nextCheckAt;
      current.nextCheckAt = roundTrip(connection, claimed.nextCheckAt);
      service.complete(work, State.RESERVE, new BigDecimal("11.00"), null, null, null, null);
      assertEquals(State.RESERVE, current.state);
      assertEquals(new BigDecimal("11.00"), current.providerTotal);
      assertFalse(current.processing);

      current.nextCheckAt = Instant.now().minusSeconds(1);
      claimed = service.claim(order.getId());
      work = checkout(claimed.state); work.nextCheckAt = claimed.nextCheckAt;
      current.nextCheckAt = roundTrip(connection, claimed.nextCheckAt);
      service.fail(work, "PROVIDER_ERROR_RESERVE");
      assertEquals(State.REVIEW, current.state);
      assertEquals("PROVIDER_ERROR_RESERVE", current.reviewReason);
      assertFalse(current.processing);
    }
  }

  @Test
  public void reconciliationClaimRetainsItsTokenAfterReload() throws Exception {
    try (var connection = connection()) {
      var order = new Order(); order.setId(785L); order.setTicketProviderCode("BILEDO");
      var current = checkout(State.REVIEW);
      current.providerOrderRef = "fixture-provider-order";
      current.reviewReason = "CHECK_FETCH_TICKETS";
      current.paidAt = Instant.now(); current.retailTotalMinor = 1100; current.paidMinor = 1100;
      var database = database(order, current, null);
      var service = new ExternalCheckoutTransactions() {{ em = database; }};
      var claimed = service.claimReconciliation(order.getHash());
      var work = checkout(claimed.state); work.nextCheckAt = claimed.nextCheckAt;
      current.nextCheckAt = roundTrip(connection, claimed.nextCheckAt);
      service.fail(work, "RECONCILIATION_FAILED");
      assertEquals("RECONCILIATION_FAILED", current.reviewReason);
      assertFalse(current.processing);
    }
  }

  @Test
  public void refundCanRecordPaymentAttemptAndFinishAfterReload() throws Exception {
    try (var connection = connection()) {
      var order = new Order(); order.setId(785L);
      var checkout = checkout(State.ISSUED);
      var refund = new ExternalTicketRefund();
      refund.id = UUID.randomUUID(); refund.orderId = order.getId();
      refund.state = "TPAY_PENDING"; refund.environment = "sandbox";
      refund.nextCheckAt = Instant.now().minusSeconds(1);
      var database = database(order, checkout, refund);
      var service = new ExternalRefundTransactions() {{ em = database; }};
      var work = service.claim(refund.id, order.getHash(), false);
      assertNotNull(work);
      refund.nextCheckAt = roundTrip(connection, work.lease());
      assertTrue(service.markPaymentAttempted(work));
      assertFalse(service.markPaymentAttempted(work));
      service.finish(work, "TPAY_PENDING", "fixture-refund", false);
      assertFalse(refund.processing);
      assertEquals("fixture-refund", refund.paymentRef);
    }
  }

  private ExternalCheckout checkout(State state) {
    var checkout = new ExternalCheckout();
    checkout.orderId = 785L; checkout.state = state;
    checkout.nextCheckAt = Instant.now().minusSeconds(1);
    checkout.selection = new ExternalTicketSelection();
    checkout.selection.providerCode = "BILEDO"; checkout.selection.environment = "sandbox";
    return checkout;
  }

  private EntityManager database(Order order, ExternalCheckout checkout, ExternalTicketRefund refund) {
    return (EntityManager) Proxy.newProxyInstance(EntityManager.class.getClassLoader(),
        new Class<?>[]{EntityManager.class}, (proxy, method, args) -> {
          if (method.getName().equals("find")) {
            if (args[0] == Order.class) return order;
            if (args[0] == ExternalCheckout.class) return checkout;
            if (args[0] == ExternalTicketRefund.class) return refund;
          }
          if (method.getName().equals("refresh")) return null;
          if (method.getName().equals("createQuery")) {
            return Proxy.newProxyInstance(TypedQuery.class.getClassLoader(),
                new Class<?>[]{TypedQuery.class}, (query, operation, values) -> {
                  if (operation.getName().equals("getResultList")) return java.util.List.of(order);
                  if (operation.getName().equals("getSingleResult")) return 0L;
                  return query;
                });
          }
          throw new AssertionError(method);
        });
  }
}
