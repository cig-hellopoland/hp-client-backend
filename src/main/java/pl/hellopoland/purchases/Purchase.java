package pl.hellopoland.purchases;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** One customer payment; supplier orders retain their own lifecycle. */
@Entity
@Table(name = "shared_purchase")
public class Purchase {
  @Id UUID id;
  @Column(name="request_key", nullable=false, unique=true) UUID requestKey;
  @Column(nullable=false, length=64) String fingerprint;
  @Column(name="user_id") Long userId;
  @Column(name="details_json", nullable=false, columnDefinition="text") String detailsJson;
  @Column(nullable=false, length=32) String state;
  @Column(name="total_minor", nullable=false) int totalMinor;
  @Column(name="payment_id") String paymentId;
  @Column(name="payment_statement") String paymentStatement;
  @Column(name="payment_url", columnDefinition="text") String paymentUrl;
  @Column(name="payment_deadline") Instant paymentDeadline;
  @Column(name="paid_at") Instant paidAt;
  @Column(name="paid_minor") Integer paidMinor;
  @Column(name="payment_accepted", nullable=false) boolean paymentAccepted;
  @Column(name="review_reason") String reviewReason;
  @Column(name="created_at", nullable=false) Instant createdAt;
  @Column(name="next_check_at", nullable=false) Instant nextCheckAt;
  @Column(nullable=false) boolean processing;
  public boolean paymentAccepted() { return paymentAccepted; }
}
