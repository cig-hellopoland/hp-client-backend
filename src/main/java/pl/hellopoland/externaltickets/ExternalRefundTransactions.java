package pl.hellopoland.externaltickets;

import jakarta.ejb.Stateless;
import jakarta.persistence.LockModeType;
import pl.hellopoland.bo.Order;
import pl.hellopoland.bo.OrderEntry;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.exception.notfound.ResourceNotFoundException;
import pl.hellopoland.service.ServiceSuperclass;
import java.time.Instant;
import java.util.*;

@Stateless
public class ExternalRefundTransactions extends ServiceSuperclass {
  private static final Set<String> AUTOMATIC = Set.of("REQUESTED", "PROVIDER_PENDING", "PROVIDER_CONFIRMED", "TPAY_PENDING");

  public List<TicketView> tickets(String hash) {
    var order = order(hash, false);
    var checkout = em.find(ExternalCheckout.class, order.getId());
    if (checkout == null) throw new ResourceNotFoundException();
    var refunds = em.createQuery("from ExternalTicketRefund where orderId = :id", ExternalTicketRefund.class)
        .setParameter("id", order.getId()).getResultList();
    return em.createQuery("from ExternalIssuedTicket where orderId = :id order by ticketRef", ExternalIssuedTicket.class)
        .setParameter("id", order.getId()).getResultList().stream().map(ticket -> {
          var refund = refunds.stream().filter(row -> row.ticketRef.equals(ticket.ticketRef)).findFirst().orElse(null);
          return new TicketView(ticket.ticketRef, ticket.providerStatus, refund == null ? null : refund.id,
              refund == null ? null : refund.state, refund == null ? null : refund.paymentRef,
              checkout.retailTotalMinor / checkout.quantity,
              refund == null ? null : ExternalRefundDelivery.status(refund), refund == null ? null : refund.mailSentAt);
        }).toList();
  }

  public UUID request(String hash, String reference, String note) {
    var order = order(hash, true);
    var checkout = em.find(ExternalCheckout.class, order.getId(), LockModeType.PESSIMISTIC_WRITE);
    if (checkout == null) throw new ResourceNotFoundException();
    var ticket = ticket(checkout, reference);
    var previous = em.createQuery("from ExternalTicketRefund where orderId = :id and ticketRef = :ticket", ExternalTicketRefund.class)
        .setParameter("id", order.getId()).setParameter("ticket", reference).getResultList();
    if (!previous.isEmpty()) return previous.getFirst().id;
    if (checkout.state != ExternalCheckout.State.ISSUED
        || !"sandbox".equals(checkout.selection.environment) || checkout.paidAt == null
        || !Objects.equals(checkout.paidMinor, checkout.retailTotalMinor) || "CHARGEBACK".equals(checkout.reviewReason)
        || order.getTPayPaymentId() == null || note == null || note.isBlank() || note.length() > 1000) {
      throw new ConflictingException("Zwrot wymaga opłaconego zamówienia sandbox i uzasadnienia.");
    }
    if (!"sold".equals(ticket.providerStatus)) throw new ConflictingException("Bilet nie jest aktywny.");
    var refund = new ExternalTicketRefund();
    refund.id = UUID.randomUUID();
    refund.orderId = order.getId();
    refund.providerCode = checkout.selection.providerCode;
    refund.environment = checkout.selection.environment;
    refund.ticketRef = reference;
    refund.amountMinor = checkout.retailTotalMinor / checkout.quantity;
    refund.note = note.strip();
    refund.requestedBy = ctx.getCallerPrincipal().getName();
    refund.requestedAt = Instant.now();
    refund.nextCheckAt = refund.requestedAt;
    refund.state = "REQUESTED";
    em.persist(refund);
    return refund.id;
  }

  public List<UUID> due() {
    return em.createQuery("select r.id from ExternalTicketRefund r where r.state in :states and r.nextCheckAt <= :now order by r.nextCheckAt", UUID.class)
        .setParameter("states", AUTOMATIC).setParameter("now", Instant.now()).setMaxResults(20).getResultList();
  }

  public Work claim(UUID id, String hash, boolean manual) {
    var refund = em.find(ExternalTicketRefund.class, id);
    if (refund == null) throw new ResourceNotFoundException();
    var order = em.find(Order.class, refund.orderId);
    if (order.getPurchaseId() != null) {
      // Parts share a TPay transaction: serialize refund writes across the entire purchase.
      var parent = em.find(pl.hellopoland.purchases.Purchase.class, order.getPurchaseId(), LockModeType.PESSIMISTIC_WRITE);
      if (parent == null || !parent.paymentAccepted()) return null;
      Long busy = em.createQuery("""
          select count(r) from ExternalTicketRefund r, Order o
          where r.orderId = o.id and o.purchaseId = :purchase and r.id <> :id
          and (r.processing = true or (r.paymentAttempted = true and r.paymentRef is null))
          """, Long.class).setParameter("purchase", order.getPurchaseId()).setParameter("id", id).getSingleResult();
      if (busy > 0) return null;
    }
    em.refresh(order, LockModeType.PESSIMISTIC_WRITE);
    em.refresh(refund, LockModeType.PESSIMISTIC_WRITE);
    if (hash != null && !hash.equals(order.getHash())) throw new ResourceNotFoundException();
    if (refund.processing && refund.nextCheckAt.isAfter(Instant.now())) return null;
    if (refund.processing) {
      refund.processing = false;
      refund.state = "REVIEW";
      return null;
    }
    if (!manual && (!AUTOMATIC.contains(refund.state) || refund.nextCheckAt.isAfter(Instant.now()))) return null;
    if ("REFUNDED".equals(refund.state)) return null;
    Long busy = em.createQuery("select count(r) from ExternalTicketRefund r where r.orderId = :order and r.id <> :id and r.processing = true", Long.class)
        .setParameter("order", order.getId()).setParameter("id", id).getSingleResult();
    if (busy > 0) return null;
    var checkout = em.find(ExternalCheckout.class, order.getId(), LockModeType.PESSIMISTIC_WRITE);
    if (!"sandbox".equals(refund.environment) || "CHARGEBACK".equals(checkout.reviewReason)) {
      refund.state = "REVIEW";
      return null;
    }
    refund.processing = true;
    refund.nextCheckAt = ExternalWorkLease.until(Instant.now(), java.time.Duration.ofSeconds(120));
    return new Work(refund.id, refund.state, refund.nextCheckAt, checkout.providerOrderRef,
        order.getTPayPaymentId(), checkout.selection.copy(), refund.ticketRef, refund.amountMinor, refund.note, refund.paymentRef,
        refund.paymentAttempted);
  }

  public boolean markPaymentAttempted(Work work) {
    var refund = em.find(ExternalTicketRefund.class, work.id(), LockModeType.PESSIMISTIC_WRITE);
    if (refund == null || !refund.processing || refund.paymentAttempted
        || !work.lease().isAfter(Instant.now())
        || !Objects.equals(refund.nextCheckAt, work.lease())) return false;
    refund.paymentAttempted = true;
    return true;
  }

  public void finish(Work work, String state, String paymentRef, boolean invalidate) {
    var refund = em.find(ExternalTicketRefund.class, work.id());
    if (refund == null) return;
    var order = em.find(Order.class, refund.orderId, LockModeType.PESSIMISTIC_WRITE);
    em.refresh(refund, LockModeType.PESSIMISTIC_WRITE);
    if (!refund.processing || !Objects.equals(refund.nextCheckAt, work.lease())) return;
    refund.processing = false;
    refund.state = state;
    refund.nextCheckAt = Instant.ofEpochSecond((Instant.now().getEpochSecond() / 600 + 1) * 600);
    if (paymentRef != null) {
      if (order.getPurchaseId() != null && em.createQuery(
          "select count(r) from ExternalTicketRefund r where r.paymentRef = :ref and r.id <> :id", Long.class)
          .setParameter("ref", paymentRef).setParameter("id", refund.id).getSingleResult() > 0) {
        refund.state = "REVIEW";
        return;
      }
      refund.paymentRef = paymentRef;
      refund.paymentAttempted = true;
    }
    var checkout = em.find(ExternalCheckout.class, refund.orderId, LockModeType.PESSIMISTIC_WRITE);
    if (invalidate) ticket(checkout, refund.ticketRef).providerStatus = "refund_confirmed";
    if ("CHARGEBACK".equals(checkout.reviewReason)) return;
    if (invalidate || "REFUNDED".equals(state)) {
      var codes = em.createQuery("select t.accessCode from ExternalIssuedTicket t where t.orderId = :id and t.providerStatus = 'sold' order by t.ticketRef", String.class)
          .setParameter("id", refund.orderId).getResultList();
      em.find(OrderEntry.class, checkout.orderEntryId).setNumbers(new ArrayList<>(codes));
      if (codes.isEmpty()) {
        Long pending = em.createQuery("select count(r) from ExternalTicketRefund r where r.orderId = :id and r.state <> 'REFUNDED'", Long.class)
            .setParameter("id", refund.orderId).getSingleResult();
        checkout.state = pending == 0 ? ExternalCheckout.State.REFUNDED : ExternalCheckout.State.REFUND_PENDING;
        order.setStatus(Order.Status.CANCELLED);
      }
    }
  }

  private Order order(String hash, boolean lock) {
    var query = em.createQuery("from Order where hash = :hash", Order.class).setParameter("hash", hash);
    if (lock) query.setLockMode(LockModeType.PESSIMISTIC_WRITE);
    return query.getResultList().stream().findFirst().orElseThrow(ResourceNotFoundException::new);
  }

  private ExternalIssuedTicket ticket(ExternalCheckout checkout, String ref) {
    var key = new ExternalIssuedTicket.Key();
    key.providerCode = checkout.selection.providerCode;
    key.environment = checkout.selection.environment;
    key.ticketRef = ref;
    var ticket = em.find(ExternalIssuedTicket.class, key);
    if (ticket == null || !checkout.orderId.equals(ticket.orderId)) throw new ResourceNotFoundException();
    return ticket;
  }

  public record TicketView(String reference, String providerStatus, UUID refundId, String refundState, String paymentRef,
                           int amountMinor, String mailStatus, Instant mailSentAt) {}
  public record Work(UUID id, String state, Instant lease, String orderRef, String paymentTransaction,
                     ExternalTicketSelection selection, String ticketRef, int amountMinor, String note, String paymentRef,
                     boolean paymentAttempted) {}
}
