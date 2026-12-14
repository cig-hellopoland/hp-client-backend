package pl.hellopoland.externaltickets;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.time.Instant;

@Embeddable
public class ExternalTicketSelection {
  @Column(name = "provider_code", nullable = false, length = 48)
  String providerCode;
  @Column(nullable = false, length = 32)
  String environment;
  @Column(name = "partner_ref", nullable = false)
  String partnerRef;
  @Column(name = "event_ref", nullable = false)
  String eventRef;
  @Column(name = "venue_ref")
  String venueRef;
  @Column(name = "term_ref", nullable = false)
  String termRef;
  @Column(name = "place_ref", nullable = false)
  String placeRef;
  @Column(name = "variant_ref", nullable = false)
  String variantRef;
  @Column(name = "entry_at", nullable = false)
  Instant entryAt;
  @Column(nullable = false)
  boolean numbered;
  @Column(name = "capacity_limited", nullable = false)
  boolean capacityLimited;
  @Column(name = "place_group_ref")
  String placeGroupRef;

  protected ExternalTicketSelection() {
  }

  public ExternalTicketSelection(String providerCode, String environment, String partnerRef,
      String eventRef, String venueRef, String termRef, String placeRef, String variantRef, Instant entryAt) {
    this.providerCode = providerCode;
    this.environment = environment;
    this.partnerRef = partnerRef;
    this.eventRef = eventRef;
    this.venueRef = venueRef;
    this.termRef = termRef;
    this.placeRef = placeRef;
    this.variantRef = variantRef;
    this.entryAt = entryAt;
  }

  ExternalTicketSelection copy() {
    var copy = new ExternalTicketSelection();
    copy.providerCode = providerCode;
    copy.environment = environment;
    copy.partnerRef = partnerRef;
    copy.eventRef = eventRef;
    copy.venueRef = venueRef;
    copy.termRef = termRef;
    copy.placeRef = placeRef;
    copy.variantRef = variantRef;
    copy.entryAt = entryAt;
    copy.numbered = numbered;
    copy.capacityLimited = capacityLimited;
    copy.placeGroupRef = placeGroupRef;
    return copy;
  }

  public String providerCode() { return providerCode; }
  public String environment() { return environment; }
  public String partnerRef() { return partnerRef; }
  public String eventRef() { return eventRef; }
  public String venueRef() { return venueRef; }
  public String termRef() { return termRef; }
  public String placeRef() { return placeRef; }
  public String variantRef() { return variantRef; }
  public Instant entryAt() { return entryAt; }
  public boolean numbered() { return numbered; }
  public boolean capacityLimited() { return capacityLimited; }
  public String placeGroupRef() { return placeGroupRef; }

  public ExternalTicketSelection withPlaces(boolean numbered, boolean limited, String groupRef) {
    this.numbered = numbered;
    this.capacityLimited = limited;
    this.placeGroupRef = groupRef;
    return this;
  }
}
