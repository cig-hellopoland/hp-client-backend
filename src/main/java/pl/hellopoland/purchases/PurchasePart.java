package pl.hellopoland.purchases;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name="shared_purchase_part")
public class PurchasePart {
  @Id @Column(name="order_id") Long orderId;
  @Column(name="purchase_id", nullable=false) UUID purchaseId;
  @Column(name="provider_code", nullable=false, length=48) String providerCode;
  @Column(name="total_minor", nullable=false) int totalMinor;
  @Column(nullable=false, length=32) String state;
  @Column(name="expires_at") Instant expiresAt;
}
