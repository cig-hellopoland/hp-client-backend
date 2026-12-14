package pl.hellopoland.externaltickets;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Ticket providers that do not use the HelloTicket order or catalogue service. */
public interface ExternalTicketAdapter {
  String providerCode();

  boolean canRead(String environment);

  boolean canSell(String environment);

  default java.util.function.Predicate<ExternalTicketSelection> availabilityCheck() {
    return this::isAvailable;
  }

  default boolean isAvailable(ExternalTicketSelection selection) {
    return quote(selection, 1).isPresent();
  }

  /** Recheck the selection, quantity and current purchase cost. */
  Optional<BigDecimal> quote(ExternalTicketSelection selection, int quantity);

  String reserve(ExternalTicketSelection selection, int quantity, BigDecimal total);

  default PurchaseDetails purchaseDetails(ExternalTicketSelection selection) {
    return new PurchaseDetails(1, 20, List.of(), List.of());
  }

  default Optional<BigDecimal> quote(ExternalTicketSelection selection, int quantity, ExternalPurchaseData purchase) {
    return quote(selection, quantity);
  }

  default String reserve(ExternalTicketSelection selection, int quantity, BigDecimal total,
      ExternalPurchaseData purchase, UUID cartRef) {
    return reserve(selection, quantity, total);
  }

  default List<IssuedTicket> fetchTickets(String ref, ExternalTicketSelection selection, ExternalPurchaseData purchase) {
    return fetchTickets(ref, selection);
  }

  default void requestRefund(String orderRef, String ticketRef, String note) {
    throw new UnsupportedOperationException("Provider refunds unavailable");
  }

  default String ticketStatus(String orderRef, String ticketRef) {
    throw new UnsupportedOperationException("Provider ticket status unavailable");
  }

  Reservation inspect(String providerOrderRef);

  void settle(String providerOrderRef);

  List<IssuedTicket> fetchTickets(String providerOrderRef, ExternalTicketSelection selection);

  enum State { WAITING, ACCEPTED, SETTLING, PAID, REJECTED, UNKNOWN }

  record Reservation(State state, Instant expiresAt, BigDecimal total) {}

  record IssuedTicket(String reference, String accessCode, String seatLabel) {
    public IssuedTicket(String reference, String accessCode) { this(reference, accessCode, null); }
  }
  record Seat(String reference, String label) {}
  record Regulation(String reference, String version, String title, String content, String url) {}
  record PurchaseDetails(int minimumQuantity, int maximumQuantity, List<Seat> seats, List<Regulation> regulations) {}
}
