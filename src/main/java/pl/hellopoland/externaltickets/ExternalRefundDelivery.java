package pl.hellopoland.externaltickets;

import jakarta.ejb.Stateless;
import jakarta.persistence.LockModeType;
import pl.hellopoland.bo.Order;
import pl.hellopoland.bo.OrderEntry;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.exception.notfound.ResourceNotFoundException;
import pl.hellopoland.service.ServiceSuperclass;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Each claim commits before SMTP; an uncertain send always needs an operator decision. */
@Stateless
public class ExternalRefundDelivery extends ServiceSuperclass {
  public List<UUID> pending() {
    return em.createQuery("""
        select r.id from ExternalTicketRefund r where r.state = 'REFUNDED'
          and r.mailAttemptedAt is null and r.mailReview = false
          and r.mailSentAt is null order by r.requestedAt, r.id
        """, UUID.class).setMaxResults(100).getResultList();
  }

  public Delivery claim(UUID id, String hash, String requestKey) {
    var refund = em.find(ExternalTicketRefund.class, id, LockModeType.PESSIMISTIC_WRITE);
    if (refund == null) throw new ResourceNotFoundException();
    var order = em.find(Order.class, refund.orderId);
    if (hash != null && !hash.equals(order.getHash())) throw new ResourceNotFoundException();
    boolean manual = hash != null;
    if (manual && (requestKey == null || !requestKey.matches("[A-Za-z0-9_-]{16,64}"))) {
      throw new ConflictingException("Brak poprawnego identyfikatora wysyłki.");
    }
    if (!"REFUNDED".equals(refund.state) || refund.mailSentAt != null) return null;
    if (!manual && (refund.mailAttemptedAt != null || refund.mailReview)) return null;
    if (manual && Objects.equals(requestKey, refund.mailAttemptId)) return null;
    if (manual && "SENDING".equals(status(refund))) {
      throw new ConflictingException("Wysyłka już trwa. Sprawdź jej wynik za 10 minut.");
    }
    var checkout = em.find(ExternalCheckout.class, refund.orderId);
    var entry = em.find(OrderEntry.class, checkout.orderEntryId);
    String recipient = order.getDetails() == null ? null : order.getDetails().getEmail();
    refund.mailAttemptId = manual ? requestKey : UUID.randomUUID().toString();
    refund.mailAttemptedAt = Instant.now();
    refund.mailAttemptedBy = manual ? ctx.getCallerPrincipal().getName() : "system";
    refund.mailReview = recipient == null || recipient.isBlank();
    if (refund.mailReview) return null;
    return new Delivery(refund.id, refund.mailAttemptId, recipient, refund.orderId, entry.getName(),
        refund.amountMinor, "sandbox".equals(refund.environment));
  }

  public void finish(Delivery delivery, boolean sent) {
    var refund = em.find(ExternalTicketRefund.class, delivery.id(), LockModeType.PESSIMISTIC_WRITE);
    if (refund == null || !Objects.equals(refund.mailAttemptId, delivery.attemptId()) || refund.mailSentAt != null) return;
    if (sent) refund.mailSentAt = Instant.now();
    refund.mailReview = !sent;
  }

  static String status(ExternalTicketRefund refund) {
    if (!"REFUNDED".equals(refund.state)) return null;
    if (refund.mailSentAt != null) return "SENT";
    if (refund.mailReview) return "REVIEW";
    if (refund.mailAttemptedAt == null) return "PENDING";
    return refund.mailAttemptedAt.plusSeconds(600).isAfter(Instant.now()) ? "SENDING" : "REVIEW";
  }

  public record Delivery(UUID id, String attemptId, String email, long orderId, String ticketName,
                         int amountMinor, boolean sandbox) {
    String subject() { return (sandbox ? "[TEST] " : "") + "Zwrot płatności — HelloPoland, zamówienie " + orderId; }
    String body() {
      return (sandbox ? "To wiadomość testowa ze środowiska sandbox. Nie dotyczy rzeczywistych środków.\n\n" : "")
          + "Potwierdzamy zakończenie zwrotu płatności przez operatora TPay.\n"
          + "Zamówienie: " + orderId + "\nNumer zwrotu: " + id + "\nBilet: " + ticketName + " (1 szt.)\n"
          + "Kwota zwrotu: " + BigDecimal.valueOf(amountMinor, 2).toPlainString().replace('.', ',') + " PLN\n\n"
          + "Ten bilet został unieważniony. Wiadomość dotyczy tylko wskazanego biletu; "
          + "pozostałe bilety w zamówieniu zachowują swój dotychczasowy status.\n"
          + "Termin zaksięgowania środków zależy od banku i metody płatności.\n\nZespół HelloPoland";
    }
  }
}
