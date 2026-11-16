package pl.hellopoland.externaltickets;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Ticket providers that do not use the HelloTicket order or catalogue service. */
public interface ExternalTicketAdapter {
  String providerCode();

  boolean canRead(String environment);

  boolean canSell(String environment);

  default boolean isAvailable(ExternalTicketSelection selection) {
    return quote(selection, 1).isPresent();
  }

  /** Recheck the selection, quantity and current purchase cost. */
  Optional<BigDecimal> quote(ExternalTicketSelection selection, int quantity);

  String reserve(ExternalTicketSelection selection, int quantity, BigDecimal total);

  Reservation inspect(String providerOrderRef);

  void settle(String providerOrderRef);

  List<IssuedTicket> fetchTickets(String providerOrderRef, ExternalTicketSelection selection);

  enum State { WAITING, ACCEPTED, SETTLING, PAID, REJECTED, UNKNOWN }

  record Reservation(State state, Instant expiresAt, BigDecimal total) {}

  record IssuedTicket(String reference, String accessCode) {}
}
