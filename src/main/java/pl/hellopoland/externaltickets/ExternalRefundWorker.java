package pl.hellopoland.externaltickets;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.*;
import jakarta.inject.Inject;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.tpay.TPayClient;
import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Singleton
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class ExternalRefundWorker {
  @Inject ExternalRefundTransactions transactions;
  @Inject ExternalTicketAdapters adapters;
  @Inject TPayClient payments;

  @Schedule(hour = "*", minute = "*/10", persistent = false)
  public void run() {
    for (var id : transactions.due()) {
      var work = transactions.claim(id, null, false);
      if (work != null) process(work);
    }
  }

  void process(ExternalRefundTransactions.Work work) {
    try {
      var adapter = adapter(work);
      switch (work.state()) {
        case "REQUESTED" -> {
          adapter.requestRefund(work.orderRef(), work.ticketRef(), work.note());
          transactions.finish(work, "PROVIDER_PENDING", null, false);
        }
        case "PROVIDER_PENDING" -> inspectSupplier(work, adapter);
        case "PROVIDER_CONFIRMED" -> {
          if (work.paymentAttempted()) {
            transactions.finish(work, "REVIEW", null, false);
            return;
          }
          var known = payments.sandboxRefunds(work.paymentTransaction()).stream()
              .map(TPayClient.Refund::reference).collect(Collectors.toSet());
          if (!transactions.markPaymentAttempted(work)) return;
          var refund = payments.sandboxRefund(work.paymentTransaction(), amount(work), known);
          completePayment(work, refund);
        }
        case "TPAY_PENDING" -> inspectPayment(work, work.paymentRef());
        default -> transactions.finish(work, "REVIEW", null, false);
      }
    } catch (RuntimeException failure) {
      // Reading a pending status is safe to retry; an uncertain write needs reconciliation.
      boolean readOnly = Set.of("PROVIDER_PENDING", "TPAY_PENDING").contains(work.state());
      transactions.finish(work, readOnly ? work.state() : "REVIEW", work.paymentRef(), false);
    }
  }

  @RolesAllowed({"root", "admin", "helpdesk_support"})
  public void check(String hash, UUID id, String paymentReference) {
    var work = transactions.claim(id, hash, true);
    if (work == null) throw new ConflictingException("Zwrot jest już przetwarzany albo zakończony.");
    try {
      var adapter = adapter(work);
      if ("REQUESTED".equals(work.state())) {
        process(work);
        return;
      }
      if (paymentReference != null && !paymentReference.isBlank()) {
        if (!"refund_confirmed".equals(adapter.ticketStatus(work.orderRef(), work.ticketRef()))) {
          transactions.finish(work, "REVIEW", null, false);
          return;
        }
        inspectPayment(work, paymentReference);
      } else if (work.paymentRef() != null) {
        inspectPayment(work, work.paymentRef());
      } else if (work.paymentAttempted()) {
        transactions.finish(work, "REVIEW", null, false);
      } else {
        inspectSupplier(work, adapter);
      }
    } catch (RuntimeException failure) {
      transactions.finish(work, "REVIEW", null, false);
    }
  }

  private void inspectSupplier(ExternalRefundTransactions.Work work, ExternalTicketAdapter adapter) {
    String status = adapter.ticketStatus(work.orderRef(), work.ticketRef());
    boolean confirmed = "refund_confirmed".equals(status);
    transactions.finish(work, confirmed ? "PROVIDER_CONFIRMED" : "PROVIDER_PENDING", null, confirmed);
  }

  private void inspectPayment(ExternalRefundTransactions.Work work, String reference) {
    var refund = payments.sandboxRefunds(work.paymentTransaction()).stream()
        .filter(item -> reference.equals(item.reference())).findFirst().orElseThrow();
    completePayment(work, refund);
  }

  private void completePayment(ExternalRefundTransactions.Work work, TPayClient.Refund refund) {
    if (!"PLN".equals(refund.currency()) || amount(work).compareTo(refund.amount()) != 0
        || (work.paymentRef() != null && !work.paymentRef().equals(refund.reference()))) {
      transactions.finish(work, "REVIEW", null, false);
      return;
    }
    String next = Set.of("done", "authorized").contains(refund.status()) ? "REFUNDED"
        : Set.of("cancel", "declined").contains(refund.status()) ? "REVIEW" : "TPAY_PENDING";
    transactions.finish(work, next, refund.reference(), true);
  }

  private ExternalTicketAdapter adapter(ExternalRefundTransactions.Work work) {
    if (!"sandbox".equals(work.selection().environment) || !payments.usesSandbox()) {
      throw new IllegalStateException("Refunds require both sandbox environments");
    }
    return adapters.find(work.selection().providerCode).filter(item -> item.canRead(work.selection().environment))
        .orElseThrow();
  }
  private BigDecimal amount(ExternalRefundTransactions.Work work) { return BigDecimal.valueOf(work.amountMinor(), 2); }
}
