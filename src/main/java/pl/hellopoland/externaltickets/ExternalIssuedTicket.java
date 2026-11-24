package pl.hellopoland.externaltickets;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.util.Objects;

@Entity
@Table(name = "external_issued_ticket")
@IdClass(ExternalIssuedTicket.Key.class)
public class ExternalIssuedTicket {
  @Id
  @Column(name = "provider_code", length = 48)
  String providerCode;
  @Id
  @Column(length = 32)
  String environment;
  @Id
  @Column(name = "ticket_ref")
  String ticketRef;
  @Column(name = "order_id", nullable = false)
  Long orderId;
  @Column(name = "access_code", nullable = false)
  String accessCode;
  @Column(name = "provider_status", nullable = false)
  String providerStatus = "sold";
  @Column(name = "seat_label", columnDefinition = "text")
  String seatLabel;

  public static class Key implements Serializable {
    String providerCode;
    String environment;
    String ticketRef;

    public Key() {
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof Key key && Objects.equals(providerCode, key.providerCode)
          && Objects.equals(environment, key.environment) && Objects.equals(ticketRef, key.ticketRef);
    }

    @Override
    public int hashCode() {
      return Objects.hash(providerCode, environment, ticketRef);
    }
  }
}
