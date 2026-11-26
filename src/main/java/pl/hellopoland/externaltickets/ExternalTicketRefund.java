package pl.hellopoland.externaltickets;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "external_ticket_refund")
public class ExternalTicketRefund {
  @Id UUID id;
  @Column(name = "order_id", nullable = false) Long orderId;
  @Column(name = "provider_code", nullable = false) String providerCode;
  @Column(nullable = false) String environment;
  @Column(name = "ticket_ref", nullable = false) String ticketRef;
  @Column(name = "amount_minor", nullable = false) int amountMinor;
  @Column(nullable = false, length = 1000) String note;
  @Column(name = "requested_by", nullable = false) String requestedBy;
  @Column(name = "requested_at", nullable = false) Instant requestedAt;
  @Column(nullable = false) String state;
  @Column(name = "payment_ref") String paymentRef;
  @Column(name = "payment_attempted", nullable = false) boolean paymentAttempted;
  @Column(nullable = false) boolean processing;
  @Column(name = "next_check_at", nullable = false) Instant nextCheckAt;
  @Column(name = "mail_attempt_id", length = 64) String mailAttemptId;
  @Column(name = "mail_attempted_at") Instant mailAttemptedAt;
  @Column(name = "mail_sent_at") Instant mailSentAt;
  @Column(name = "mail_attempted_by") String mailAttemptedBy;
  @Column(name = "mail_review", nullable = false) boolean mailReview;
}
