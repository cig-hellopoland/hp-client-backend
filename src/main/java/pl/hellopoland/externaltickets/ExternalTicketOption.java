package pl.hellopoland.externaltickets;

import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "external_ticket_option")
public class ExternalTicketOption {
  static final Duration MAX_SYNC_AGE = Duration.ofMinutes(10);
  @Id
  UUID id;
  @Column(name = "offer_id", nullable = false)
  Long offerId;
  @Embedded
  ExternalTicketSelection selection;
  @Column(name = "ticket_name", nullable = false)
  String ticketName;
  @Column(name = "retail_price_minor", nullable = false)
  int retailPriceMinor;
  @Column(nullable = false)
  boolean enabled;
  @Column(name = "sync_status", length = 32)
  String syncStatus;
  @Column(name = "synced_at")
  Instant syncedAt;
  @Column(name = "period_import_id")
  UUID periodImportId;
  @Column(name = "period_rule")
  String periodRule;

  boolean hasCurrentAvailability(Instant now) {
    return "AVAILABLE".equals(syncStatus) && syncedAt != null
        && syncedAt.isAfter(now.minus(MAX_SYNC_AGE));
  }
}
