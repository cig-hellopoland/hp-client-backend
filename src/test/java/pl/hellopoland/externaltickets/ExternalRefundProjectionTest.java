package pl.hellopoland.externaltickets;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.Test;
import pl.hellopoland.bo.Order;
import pl.hellopoland.bo.OrderEntry;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.*;
import static org.junit.Assert.*;

public class ExternalRefundProjectionTest {
  @Test
  public void partialRefundKeepsOnlyOtherActiveTicketsAndFullRefundWaitsForEveryPayment() {
    var db = new Database();
    db.finish(db.work(0), "PROVIDER_CONFIRMED", null, true);
    assertNull(ExternalRefundDelivery.status(db.refunds.get(0)));
    assertTrue(db.refunds.get(0).nextCheckAt.isAfter(Instant.now()));
    assertTrue(db.refunds.get(0).nextCheckAt.isBefore(Instant.now().plusSeconds(601)));
    assertEquals(0, db.refunds.get(0).nextCheckAt.getEpochSecond() % 600);
    assertEquals(List.of("0000000000000002"), db.entry.getNumbers());
    assertEquals(ExternalCheckout.State.ISSUED, db.checkout.state);
    assertEquals(Order.Status.CONFIRMED, db.order.getStatus());
    assertEquals("sold", db.tickets.get(1).providerStatus);
    db.finish(db.work(0), "REFUNDED", "rf_1", true);
    assertEquals("PENDING", ExternalRefundDelivery.status(db.refunds.get(0)));
    db.finish(db.work(1), "PROVIDER_CONFIRMED", null, true);
    assertTrue(db.entry.getNumbers().isEmpty());
    assertEquals(ExternalCheckout.State.REFUND_PENDING, db.checkout.state);
    assertEquals(Order.Status.CANCELLED, db.order.getStatus());
    db.finish(db.work(1), "REFUNDED", "rf_2", true);
    assertEquals(ExternalCheckout.State.REFUNDED, db.checkout.state);
    assertEquals(2000, db.checkout.retailTotalMinor);
  }

  @Test
  public void staleResponseAndChargebackCannotRestoreTicketProjection() {
    var db = new Database();
    var stale = db.work(0);
    db.refunds.get(0).nextCheckAt = Instant.now().plusSeconds(60);
    db.finish(stale, "REFUNDED", "wrong", true);
    assertEquals("sold", db.tickets.get(0).providerStatus);
    assertNull(db.refunds.get(0).paymentRef);
    db.checkout.state = ExternalCheckout.State.REVIEW;
    db.checkout.reviewReason = "CHARGEBACK";
    db.entry.setNumbers(new ArrayList<>());
    db.finish(db.work(0), "REFUNDED", "rf_1", true);
    assertTrue(db.entry.getNumbers().isEmpty());
    assertEquals(ExternalCheckout.State.REVIEW, db.checkout.state);
  }

  private static class Database extends ExternalRefundTransactions {
    final Order order = new Order();
    final OrderEntry entry = new OrderEntry();
    final ExternalCheckout checkout = new ExternalCheckout();
    final List<ExternalIssuedTicket> tickets = new ArrayList<>();
    final List<ExternalTicketRefund> refunds = new ArrayList<>();

    Database() {
      order.setStatus(Order.Status.CONFIRMED);
      checkout.orderId = 1L;
      checkout.orderEntryId = 2L;
      checkout.state = ExternalCheckout.State.ISSUED;
      checkout.retailTotalMinor = 2000;
      checkout.quantity = 2;
      checkout.selection = new ExternalTicketSelection("THIRD_VENDOR", "sandbox", "p", "e", "v", "t", "l", "c", Instant.now());
      for (int index = 0; index < 2; index++) {
        var ticket = new ExternalIssuedTicket();
        ticket.orderId = 1L;
        ticket.ticketRef = "ticket-" + index;
        ticket.accessCode = "000000000000000" + (index + 1);
        tickets.add(ticket);
        var refund = new ExternalTicketRefund();
        refund.id = UUID.randomUUID();
        refund.orderId = 1L;
        refund.ticketRef = ticket.ticketRef;
        refund.state = "REQUESTED";
        refunds.add(refund);
      }
      entry.setNumbers(new ArrayList<>(tickets.stream().map(ticket -> ticket.accessCode).toList()));
      em = (EntityManager) Proxy.newProxyInstance(EntityManager.class.getClassLoader(), new Class<?>[]{EntityManager.class},
          (proxy, method, args) -> {
            if (method.getName().equals("refresh")) return null;
            if (method.getName().equals("find")) {
              if (args[0] == Order.class) return order;
              if (args[0] == OrderEntry.class) return entry;
              if (args[0] == ExternalCheckout.class) return checkout;
              if (args[0] == ExternalTicketRefund.class) return refunds.stream().filter(row -> row.id.equals(args[1])).findFirst().orElse(null);
              if (args[0] == ExternalIssuedTicket.class) return tickets.stream()
                  .filter(row -> row.ticketRef.equals(((ExternalIssuedTicket.Key) args[1]).ticketRef)).findFirst().orElse(null);
            }
            if (method.getName().equals("createQuery")) {
              String hql = (String) args[0];
              return Proxy.newProxyInstance(TypedQuery.class.getClassLoader(), new Class<?>[]{TypedQuery.class},
                  (query, operation, parameters) -> switch (operation.getName()) {
                    case "setParameter" -> query;
                    case "getResultList" -> tickets.stream().filter(row -> row.providerStatus.equals("sold")).map(row -> row.accessCode).toList();
                    case "getSingleResult" -> refunds.stream().filter(row -> !row.state.equals("REFUNDED")).count();
                    default -> throw new AssertionError(hql + ": " + operation);
                  });
            }
            throw new AssertionError(method);
          });
    }

    Work work(int index) {
      var refund = refunds.get(index);
      refund.processing = true;
      refund.nextCheckAt = Instant.now().plusSeconds(120);
      return new Work(refund.id, refund.state, refund.nextCheckAt, "order", "payment", checkout.selection,
          refund.ticketRef, 1000, "Odwołano", refund.paymentRef, refund.paymentAttempted);
    }
  }
}
