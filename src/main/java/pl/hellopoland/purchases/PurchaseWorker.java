package pl.hellopoland.purchases;

import jakarta.annotation.security.DeclareRoles;
import jakarta.annotation.security.RunAs;
import jakarta.ejb.*;
import jakarta.inject.Inject;
import pl.hellopoland.bo.TicketProvider;
import pl.hellopoland.externaltickets.ExternalCheckoutTransactions;
import pl.hellopoland.service.OrderService;
import pl.hellopoland.service.ServiceSuperclass;
import pl.hellopoland.tpay.TPayClient;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;

@Singleton
@DeclareRoles(PurchaseWorker.ROLE)
@RunAs(PurchaseWorker.ROLE)
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class PurchaseWorker extends ServiceSuperclass {
  static final String ROLE = "purchase_worker";
  private static final System.Logger LOG = System.getLogger(PurchaseWorker.class.getName());

  @Inject PurchaseTransactions transactions;
  @Inject ExternalCheckoutTransactions external;
  @Inject OrderService orders;
  @Inject TPayClient payments;

  @Schedule(second = "*/2", minute = "*", hour = "*", persistent = false)
  public void run() {
    for (var id : transactions.due()) {
      var work = transactions.claim(id);
      if (work == null) continue;
      long started = System.nanoTime();
      long orderId = work.parts().isEmpty() ? 0 : work.parts().getFirst().orderId();
      try { process(work); }
      catch (RuntimeException failure) {
        String reason = failure instanceof TPayClient.OAuthFailure && "OPEN_PAYMENT".equals(work.state())
            ? "TPAY_OAUTH_FAILED" : "FAILED_" + work.state();
        transactions.review(work, reason);
        LOG.log(System.Logger.Level.WARNING, "checkout order=" + orderId + " review=" + reason
            + " error=" + failure.getClass().getSimpleName());
      } finally {
        LOG.log(System.Logger.Level.INFO, "checkout order=" + orderId + " phase=" + work.state()
            + " elapsedMs=" + (System.nanoTime() - started) / 1_000_000);
      }
    }
  }

  void process(PurchaseTransactions.Work work) {
    if (work.state().equals("PREPARING")) {
      if (work.parts().stream().anyMatch(p -> java.util.List.of("REVIEW", "REJECTED", "EXPIRED", "CANCELLED").contains(p.state()))) {
        transactions.advance(work);
        return;
      }
      var ht = work.parts().stream().filter(p -> p.state().equals("HT_PENDING")).findFirst();
      if (ht.isPresent()) {
        transactions.partStarting(work, ht.get().orderId(), "HT_RESERVING");
        var started = orders.reservePurchaseChild(ht.get().orderId());
        transactions.partFinished(work, ht.get().orderId(), started);
      } else transactions.advance(work);
    } else if (work.state().equals("OPEN_PAYMENT")) {
      boolean trial = work.parts().stream().anyMatch(p -> "sandbox".equals(p.environment()));
      if (trial && !payments.usesSandbox()) throw new IllegalStateException("Sandbox payment required");
      var checked = new HashMap<Long, Instant>();
      for (var part : work.parts()) {
        if (!TicketProvider.HELLOTICKET.equals(part.provider())) {
          long started = System.nanoTime();
          try {
            checked.put(part.orderId(), external.recheckPurchaseReservation(part.orderId()));
          } finally {
            LOG.log(System.Logger.Level.INFO, "checkout order=" + part.orderId()
                + " phase=RECHECK elapsedMs=" + (System.nanoTime() - started) / 1_000_000);
          }
        }
      }
      var opening = transactions.beginPayment(work, checked); // Commit before a non-idempotent remote request.
      if (opening == null) return;
      var base = properties.getProperty("base.url");
      if (base == null || !base.startsWith("https://")) throw new IllegalStateException("Invalid callback base URL");
      var payment = payments.createPurchaseTransaction("Zakup HP " + work.id(), work.id().toString(),
          base.replaceAll("/+$", "") + "/market/purchases/" + work.id() + "/ackPayment",
          BigDecimal.valueOf(work.totalMinor(), 2), work.details().getEmail(),
          work.details().getFirstName() + " " + work.details().getLastName(),
          work.details().getPlatform() == pl.hellopoland.bo.OrderDetails.Platform.WIDGET);
      transactions.paymentOpened(opening, payment);
    } else if (work.state().equals("FULFILLING")) {
      var ht = work.parts().stream().filter(p -> p.state().equals("HT_PAID")).findFirst();
      if (ht.isPresent()) {
        transactions.partStarting(work, ht.get().orderId(), "HT_CONFIRMING");
        orders.fulfilPurchaseChild(ht.get().orderId());
        transactions.partFinished(work, ht.get().orderId(), null);
      } else transactions.advance(work);
    } else if (work.state().equals("OPENING_PAYMENT")) {
      transactions.review(work, "PAYMENT_OUTCOME_UNKNOWN");
    } else transactions.advance(work);
  }
}
