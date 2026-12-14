package pl.hellopoland.externaltickets;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Schedule;
import jakarta.ejb.Singleton;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.inject.Inject;
import pl.hellopoland.service.OrderService;

import java.time.Duration;
import java.time.Instant;

import static pl.hellopoland.externaltickets.ExternalCheckout.State;

@Singleton
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class ExternalCheckoutWorker {
  private static final System.Logger LOG = System.getLogger(ExternalCheckoutWorker.class.getName());
  private static final Duration PROVIDER_WAIT = Duration.ofMinutes(4);
  private static final Duration PAYMENT_WINDOW = Duration.ofMinutes(2);

  @Inject
  ExternalCheckoutTransactions transactions;
  @Inject
  ExternalTicketAdapters adapters;
  @Inject
  OrderService orders;

  @Schedule(second = "*/2", minute = "*", hour = "*", persistent = false)
  public void run() {
    for (Long id : transactions.dueOrders()) {
      ExternalCheckout work = transactions.claim(id);
      if (work == null) continue;
      long started = System.nanoTime();
      State phase = work.state;
      try {
        process(work);
      } catch (RuntimeException exception) {
        LOG.log(System.Logger.Level.WARNING, "External checkout {0} requires review ({1}, {2})",
            id, work.state, exception.getClass().getSimpleName());
        transactions.fail(work, "PROVIDER_ERROR_" + work.state.name());
      } finally {
        LOG.log(System.Logger.Level.INFO, "checkout supplier order=" + id + " phase=" + phase
            + " elapsedMs=" + (System.nanoTime() - started) / 1_000_000);
      }
    }
  }

  @RolesAllowed({"root", "admin", "helpdesk_support"})
  public void reconcile(String hash) {
    var work = transactions.claimReconciliation(hash);
    try {
      var adapter = adapters.find(work.selection.providerCode)
          .filter(provider -> provider.canRead(work.selection.environment)).orElseThrow();
      var reservation = adapter.inspect(work.providerOrderRef);
      if (reservation.state() != ExternalTicketAdapter.State.PAID || !expectedAmount(work, reservation)) {
        transactions.fail(work, "PROVIDER_PAYMENT_UNCONFIRMED");
        return;
      }
      var tickets = adapter.fetchTickets(work.providerOrderRef, work.selection, ExternalPurchaseData.fromJson(work.purchaseData));
      transactions.complete(work, State.ISSUED, null, null, null, null, tickets);
    } catch (RuntimeException failure) {
      transactions.fail(work, "RECONCILIATION_FAILED");
    }
  }

  void process(ExternalCheckout work) {
    if (work.state == State.AWAITING_PAYMENT) {
      transition(work, State.EXPIRED);
      return;
    }
    var adapter = adapters.find(work.selection.providerCode)
        .filter(provider -> provider.canRead(work.selection.environment)).orElseThrow();
    switch (work.state) {
      case QUOTE -> {
        var unitCost = adapter.quote(work.selection, work.quantity, ExternalPurchaseData.fromJson(work.purchaseData));
        if (unitCost.isEmpty()) {
          transition(work, State.REJECTED);
          return;
        }
        var total = unitCost.get().multiply(java.math.BigDecimal.valueOf(work.quantity))
            .setScale(2, java.math.RoundingMode.UNNECESSARY);
        transactions.complete(work, State.RESERVE, total, null, null, null, null);
      }
      case RESERVE -> {
        String reference = adapter.reserve(work.selection, work.quantity, work.providerTotal,
            ExternalPurchaseData.fromJson(work.purchaseData), work.requestKey);
        if (reference == null || reference.isBlank() || reference.length() > 255) {
          throw new IllegalArgumentException("Missing provider order reference");
        }
        transactions.complete(work, State.WAITING_RESERVATION, null, reference, null, null, null);
      }
      case WAITING_RESERVATION -> waitForReservation(work, adapter);
      case OPEN_PAYMENT -> openPayment(work, adapter);
      case PAID -> settle(work, adapter);
      case WAITING_TICKETS -> waitForTickets(work, adapter);
      case FETCH_TICKETS -> {
        var tickets = adapter.fetchTickets(work.providerOrderRef, work.selection, ExternalPurchaseData.fromJson(work.purchaseData));
        transactions.complete(work, State.ISSUED, null, null, null, null, tickets);
      }
      default -> throw new IllegalStateException("Unexpected checkout state");
    }
  }

  private void waitForReservation(ExternalCheckout work, ExternalTicketAdapter adapter) {
    var reservation = adapter.inspect(work.providerOrderRef);
    if (reservation.state() == ExternalTicketAdapter.State.WAITING) {
      transition(work, timedOut(work) ? State.REVIEW : State.WAITING_RESERVATION);
    } else if (payable(work, reservation)) {
      transactions.complete(work, State.OPEN_PAYMENT, null, null,
          reservation.expiresAt(), null, null);
    } else {
      transition(work, reservation.state() == ExternalTicketAdapter.State.REJECTED
          ? State.REJECTED : State.REVIEW);
    }
  }

  private void openPayment(ExternalCheckout work, ExternalTicketAdapter adapter) {
    var reservation = adapter.inspect(work.providerOrderRef);
    if (!payable(work, reservation)) {
      transition(work, State.REVIEW);
      return;
    }
    if (transactions.belongsToPurchase(work.orderId)) {
      transactions.complete(work, State.AWAITING_PAYMENT, null, null, reservation.expiresAt(), null, null);
      return;
    }
    var payment = orders.openPaymentForExternalOrder(work.orderId, "sandbox".equals(work.selection.environment));
    if (payment == null || payment.transactionId == null || payment.title == null
        || payment.transactionPaymentUrl == null) {
      throw new IllegalStateException("Incomplete payment response");
    }
    transactions.complete(work, State.AWAITING_PAYMENT, null, null,
        reservation.expiresAt(), payment, null);
  }

  private void settle(ExternalCheckout work, ExternalTicketAdapter adapter) {
    var reservation = adapter.inspect(work.providerOrderRef);
    if (!expectedAmount(work, reservation)) {
      transition(work, State.REVIEW);
    } else if (reservation.state() == ExternalTicketAdapter.State.PAID) {
      transition(work, State.FETCH_TICKETS);
    } else if (reservation.state() == ExternalTicketAdapter.State.SETTLING) {
      transition(work, State.WAITING_TICKETS);
    } else if (reservation.state() == ExternalTicketAdapter.State.ACCEPTED
        && reservation.expiresAt() != null && reservation.expiresAt().isAfter(Instant.now())) {
      adapter.settle(work.providerOrderRef);
      transition(work, State.WAITING_TICKETS);
    } else {
      transition(work, State.REVIEW);
    }
  }

  private void waitForTickets(ExternalCheckout work, ExternalTicketAdapter adapter) {
    var reservation = adapter.inspect(work.providerOrderRef);
    if (reservation.state() == ExternalTicketAdapter.State.PAID && expectedAmount(work, reservation)) {
      transition(work, State.FETCH_TICKETS);
    } else if (timedOut(work) || reservation.state() == ExternalTicketAdapter.State.REJECTED
        || reservation.state() == ExternalTicketAdapter.State.UNKNOWN) {
      transition(work, State.REVIEW);
    } else {
      transition(work, State.WAITING_TICKETS);
    }
  }

  private boolean payable(ExternalCheckout work, ExternalTicketAdapter.Reservation reservation) {
    return reservation.state() == ExternalTicketAdapter.State.ACCEPTED && reservation.expiresAt() != null
        && reservation.expiresAt().isAfter(Instant.now().plus(PAYMENT_WINDOW))
        && expectedAmount(work, reservation);
  }

  private boolean expectedAmount(ExternalCheckout work, ExternalTicketAdapter.Reservation reservation) {
    return reservation.total() != null && work.providerTotal.compareTo(reservation.total()) == 0;
  }

  private boolean timedOut(ExternalCheckout work) {
    return work.updatedAt.plus(PROVIDER_WAIT).isBefore(Instant.now());
  }

  private void transition(ExternalCheckout work, State next) {
    transactions.complete(work, next, null, null, null, null, null);
  }
}
