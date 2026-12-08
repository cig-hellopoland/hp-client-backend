package pl.hellopoland.purchases;

import jakarta.ejb.*;
import jakarta.inject.Inject;
import pl.hellopoland.bo.TicketProvider;
import pl.hellopoland.externaltickets.ExternalCheckoutTransactions;
import pl.hellopoland.service.OrderService;
import pl.hellopoland.service.ServiceSuperclass;
import pl.hellopoland.tpay.TPayClient;

import java.math.BigDecimal;
import java.time.Duration;

@Singleton
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class PurchaseWorker extends ServiceSuperclass {
  @Inject PurchaseTransactions transactions;
  @Inject ExternalCheckoutTransactions external;
  @Inject OrderService orders;
  @Inject TPayClient payments;

  @Schedule(second = "*/10", minute = "*", hour = "*", persistent = false)
  public void run() {
    for (var id : transactions.due()) {
      var work = transactions.claim(id);
      if (work == null) continue;
      try { process(work); }
      catch (RuntimeException failure) {
        transactions.review(work, "FAILED_" + work.state());
        System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
            "Shared purchase {0}: {1} ({2})", id, work.state(), failure.getClass().getSimpleName());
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
      for (var part : work.parts()) {
        if (!TicketProvider.HELLOTICKET.equals(part.provider())) {
          var expiry = external.recheckPurchaseReservation(part.orderId());
          if (expiry.isBefore(work.paymentDeadline().plus(Duration.ofMinutes(
              PurchaseTransactions.minutes("shared.checkout.marginMinutes", 10)))))
            throw new IllegalStateException("Reservation window changed");
        }
      }
      var opening = transactions.beginPayment(work); // Commit before a non-idempotent remote request.
      var base = properties.getProperty("base.url");
      if (base == null || !base.startsWith("https://")) throw new IllegalStateException("Invalid callback base URL");
      var payment = payments.createTransaction("Zakup HP " + work.id(), work.id().toString(),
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
