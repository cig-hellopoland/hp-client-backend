package pl.hellopoland.externaltickets;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "external_ticket_checkout")
public class ExternalCheckout {
  enum State {
    QUOTE, RESERVE, WAITING_RESERVATION, OPEN_PAYMENT, AWAITING_PAYMENT, PAID,
    WAITING_TICKETS, FETCH_TICKETS, ISSUED, REJECTED, EXPIRED, REVIEW, REFUND_PENDING, REFUNDED
  }

  @Id
  @Column(name = "order_id")
  Long orderId;
  @Column(name = "request_key", nullable = false)
  UUID requestKey;
  @Column(name = "option_id", nullable = false)
  UUID optionId;
  @Column(name = "order_entry_id", nullable = false)
  Long orderEntryId;
  @Embedded
  ExternalTicketSelection selection;
  @Column(nullable = false)
  int quantity;
  @Column(name = "retail_total_minor", nullable = false)
  int retailTotalMinor;
  @Column(name = "provider_total", precision = 16, scale = 2)
  BigDecimal providerTotal;
  @Column(name = "provider_order_ref")
  String providerOrderRef;
  @Column(name = "reservation_expires_at")
  Instant reservationExpiresAt;
  @Column(name = "paid_at")
  Instant paidAt;
  @Column(name = "paid_minor")
  Integer paidMinor;
  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 32)
  State state;
  @Column(name = "updated_at", nullable = false)
  Instant updatedAt;
  @Column(name = "next_check_at", nullable = false)
  Instant nextCheckAt;
  @Column(nullable = false)
  boolean processing;
  @Column(name = "review_reason", length = 64)
  String reviewReason;
  @Column(name = "purchase_data", columnDefinition = "text")
  String purchaseData;
  @Column(name = "accepted_at")
  Instant acceptedAt;
  @Column(name = "delivery_token")
  UUID deliveryToken;
  @Column(name = "delivery_attempted_at")
  Instant deliveryAttemptedAt;
  @Column(name = "delivery_sent_at")
  Instant deliverySentAt;
}
