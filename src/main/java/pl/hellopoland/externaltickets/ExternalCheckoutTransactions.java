package pl.hellopoland.externaltickets;

import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import jakarta.persistence.LockModeType;
import pl.hellopoland.bo.Order;
import pl.hellopoland.bo.OrderDateEntry;
import pl.hellopoland.bo.OrderDetails;
import pl.hellopoland.bo.OrderEntry;
import pl.hellopoland.bo.OrderSightEntry;
import pl.hellopoland.bo.SightEvent;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.exception.notfound.ResourceNotFoundException;
import pl.hellopoland.service.ServiceSuperclass;
import pl.hellopoland.tpay.dto.TransactionCreated;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static pl.hellopoland.externaltickets.ExternalCheckout.State;

@Stateless
public class ExternalCheckoutTransactions extends ServiceSuperclass {
  static final Duration WORK_LEASE = Duration.ofMinutes(2);
  private static final Duration POLL_DELAY = Duration.ofSeconds(10);
  private static final List<State> WORK = List.of(State.QUOTE, State.RESERVE,
      State.WAITING_RESERVATION, State.OPEN_PAYMENT, State.AWAITING_PAYMENT,
      State.PAID, State.WAITING_TICKETS, State.FETCH_TICKETS);

  @Inject
  ExternalTicketAdapters adapters;

  public CheckoutView start(ExternalCheckoutRequest request) {
    return start(request, null);
  }

  public CheckoutView startForPurchase(ExternalCheckoutRequest request, java.util.UUID purchaseId) {
    if (purchaseId == null) throw new IllegalArgumentException("Missing purchase");
    return start(request, purchaseId);
  }

  private CheckoutView start(ExternalCheckoutRequest request, java.util.UUID purchaseId) {
    if (!validRequest(request)) {
      throw new ConflictingException("Wybierz bilet i podaj poprawne dane kupującego.");
    }
    ExternalPurchaseData purchase;
    try { purchase = new ExternalPurchaseData(request.selectedPlaces, request.acceptedRegulations); }
    catch (IllegalArgumentException | NullPointerException failure) {
      throw new ConflictingException("Sprawdź wybrane miejsca i akceptację regulaminów.");
    }
    var user = getLoggedUser();
    var previous = em.createQuery("from ExternalCheckout where requestKey = :key", ExternalCheckout.class)
        .setParameter("key", request.requestKey).getResultList().stream().findFirst();
    if (previous.isPresent()) {
      var checkout = previous.get();
      var order = em.find(Order.class, checkout.orderId);
      if (!Objects.equals(order.getPurchaseId(), purchaseId)
          || !checkout.optionId.equals(request.ticketRef) || checkout.quantity != request.quantity
          || !ExternalPurchaseData.fromJson(checkout.purchaseData).json().equals(purchase.json())
          || checkout.retailTotalMinor != (long) request.priceMinor * request.quantity
          || !Objects.equals(order.getDetails().getEmail(), request.details.getEmail())
          || !Objects.equals(order.getUser() == null ? null : order.getUser().getId(),
              user == null ? null : user.getId())) {
        throw new ConflictingException("Ten identyfikator zakupu jest już używany.");
      }
      return view(order, checkout);
    }

    var option = em.find(ExternalTicketOption.class, request.ticketRef);
    if (option == null || !option.enabled || !option.hasCurrentAvailability(Instant.now())
        || option.retailPriceMinor != request.priceMinor
        || !option.selection.entryAt.isAfter(Instant.now())) {
      throw new ConflictingException("Cena lub dostępność biletu uległa zmianie.");
    }
    var offer = em.find(SightEvent.class, option.offerId, LockModeType.PESSIMISTIC_READ);
    if (offer == null || !offer.isAccessible() || !offer.isAvailable()
        || !option.selection.providerCode.equals(offer.getTicketProviderCode())
        || adapters.find(option.selection.providerCode)
            .filter(adapter -> adapter.canSell(option.selection.environment)).isEmpty()) {
      throw new ConflictingException("Wybrana oferta jest niedostępna w sprzedaży.");
    }
    var purchaseDetails = adapters.find(option.selection.providerCode).orElseThrow().purchaseDetails(option.selection);
    validatePurchase(option.selection, request.quantity, purchase, purchaseDetails);
    long total = (long) option.retailPriceMinor * request.quantity;
    if (total <= 0 || total > Integer.MAX_VALUE) {
      throw new ConflictingException("Nieprawidłowa kwota zamówienia.");
    }

    var order = new Order();
    order.setUser(user);
    request.details.setUserLogged(user != null);
    request.details.setPlatform(OrderDetails.Platform.WEB);
    order.setDetails(request.details);
    order.setTicketProviderCode(option.selection.providerCode);
    order.setPurchaseId(purchaseId);
    em.persist(order);

    var offerEntry = new OrderSightEntry();
    offerEntry.setOrder(order);
    offerEntry.setSightEvent(offer);
    offerEntry.setAgreements(new ArrayList<>(offer.getAgreements()));
    em.persist(offerEntry);

    var dateEntry = new OrderDateEntry();
    dateEntry.setSightEntry(offerEntry);
    dateEntry.setDate(Date.from(option.selection.entryAt));
    em.persist(dateEntry);

    var orderEntry = new OrderEntry();
    orderEntry.setDateEntry(dateEntry);
    orderEntry.setQuantity(request.quantity);
    orderEntry.setName(option.ticketName);
    orderEntry.setUnitPrice(option.retailPriceMinor);
    em.persist(orderEntry);

    var checkout = new ExternalCheckout();
    checkout.orderId = order.getId();
    checkout.orderEntryId = orderEntry.getId();
    checkout.requestKey = request.requestKey;
    checkout.optionId = option.id;
    checkout.selection = option.selection.copy();
    var documents = jakarta.json.Json.createArrayBuilder();
    var labels = jakarta.json.Json.createObjectBuilder();
    purchaseDetails.seats().stream().filter(seat -> purchase.places().contains(seat.reference()))
        .forEach(seat -> labels.add(seat.reference(), seat.label()));
    purchaseDetails.regulations().forEach(rule -> documents.add(jakarta.json.Json.createObjectBuilder()
        .add("reference", rule.reference()).add("version", rule.version())
        .add("title", rule.title()).add("content", rule.content()).add("url", Objects.toString(rule.url(), ""))));
    try (var reader = jakarta.json.Json.createReader(new java.io.StringReader(purchase.json()))) {
      checkout.purchaseData = jakarta.json.Json.createObjectBuilder(reader.readObject())
          .add("regulationDocuments", documents).add("seatLabels", labels).build().toString();
    }
    checkout.acceptedAt = Instant.now();
    checkout.quantity = request.quantity;
    checkout.retailTotalMinor = (int) total;
    checkout.state = State.QUOTE;
    checkout.updatedAt = Instant.now();
    checkout.nextCheckAt = checkout.updatedAt;
    em.persist(checkout);
    em.flush();
    return view(order, checkout);
  }

  public CheckoutView status(String hash) {
    var order = em.createQuery("from Order where hash = :hash", Order.class)
        .setParameter("hash", hash).getResultList().stream().findFirst().orElse(null);
    var checkout = order == null ? null : em.find(ExternalCheckout.class, order.getId());
    if (checkout == null) {
      throw new ResourceNotFoundException();
    }
    return view(order, checkout);
  }

  public boolean belongsToPurchase(long orderId) {
    Order order = em.find(Order.class, orderId);
    return order != null && order.getPurchaseId() != null;
  }

  public PurchasePartView purchasePart(long orderId) {
    var checkout = em.find(ExternalCheckout.class, orderId);
    if (checkout == null) throw new ResourceNotFoundException();
    return new PurchasePartView(checkout.selection.providerCode, checkout.selection.environment,
        checkout.state.name(), checkout.retailTotalMinor, checkout.reservationExpiresAt, checkout.reviewReason);
  }

  public record PurchasePartView(String provider, String environment, String state, int totalMinor,
                                 Instant expiresAt, String reviewReason) {}

  public Instant recheckPurchaseReservation(long orderId) {
    var checkout = em.find(ExternalCheckout.class, orderId);
    if (checkout == null || !belongsToPurchase(orderId) || checkout.state != State.AWAITING_PAYMENT)
      throw new IllegalStateException("Supplier reservation is not ready");
    var reservation = adapters.find(checkout.selection.providerCode)
        .filter(a -> a.canSell(checkout.selection.environment)).orElseThrow().inspect(checkout.providerOrderRef);
    if (reservation.state() != ExternalTicketAdapter.State.ACCEPTED || reservation.total() == null
        || checkout.providerTotal == null || checkout.providerTotal.compareTo(reservation.total()) != 0
        || reservation.expiresAt() == null) throw new IllegalStateException("Supplier reservation changed");
    return reservation.expiresAt();
  }

  public String statusIfExternal(String hash) {
    return em.createQuery("""
        select c.state from ExternalCheckout c, Order o
        where c.orderId = o.id and o.hash = :hash
        """, State.class).setParameter("hash", hash).getResultList().stream()
        .map(State::name).findFirst().orElse(null);
  }

  public List<Long> dueOrders() {
    return em.createQuery("""
        select c.orderId from ExternalCheckout c
        where c.state in :work and c.nextCheckAt <= :now
        order by c.nextCheckAt, c.orderId
        """, Long.class).setParameter("work", WORK).setParameter("now", Instant.now())
        .setMaxResults(20).getResultList();
  }

  public ExternalCheckout claim(long orderId) {
    var order = em.find(Order.class, orderId, LockModeType.PESSIMISTIC_WRITE);
    var checkout = em.find(ExternalCheckout.class, orderId, LockModeType.PESSIMISTIC_WRITE);
    Instant now = Instant.now();
    if (order == null || checkout == null || !WORK.contains(checkout.state)
        || checkout.nextCheckAt.isAfter(now)) {
      return null;
    }
    if (checkout.processing) {
      checkout.reviewReason = "WORK_INTERRUPTED";
      finish(order, checkout, State.REVIEW, now);
      return null;
    }
    checkout.processing = true;
    checkout.nextCheckAt = ExternalWorkLease.until(now, WORK_LEASE);
    return checkout;
  }

  public ExternalCheckout claimReconciliation(String hash) {
    var order = em.createQuery("from Order where hash = :hash", Order.class)
        .setParameter("hash", hash).setLockMode(LockModeType.PESSIMISTIC_WRITE)
        .getResultList().stream().findFirst().orElseThrow(ResourceNotFoundException::new);
    var checkout = em.find(ExternalCheckout.class, order.getId(), LockModeType.PESSIMISTIC_WRITE);
    if (order.getPurchaseId() != null) {
      var parent = em.find(pl.hellopoland.purchases.Purchase.class, order.getPurchaseId());
      if (parent == null || !parent.paymentAccepted()) throw new ConflictingException("Wpłata wspólnego zakupu wymaga wyjaśnienia.");
    }
    if (checkout == null || checkout.state != State.REVIEW
        || !Objects.equals(order.getTicketProviderCode(), checkout.selection.providerCode)
        || (checkout.processing && checkout.nextCheckAt.isAfter(Instant.now()))
        || checkout.providerOrderRef == null || checkout.paidAt == null
        || !Objects.equals(checkout.paidMinor, checkout.retailTotalMinor)
        || checkout.reviewReason == null || "CHARGEBACK".equals(checkout.reviewReason)
        || "PAYMENT_AMOUNT_MISMATCH".equals(checkout.reviewReason)) {
      throw new ConflictingException("Zamówienie wymaga ręcznego wyjaśnienia wpłaty lub rezerwacji.");
    }
    checkout.processing = true;
    checkout.nextCheckAt = ExternalWorkLease.until(Instant.now(), WORK_LEASE);
    return checkout;
  }

  public void fail(ExternalCheckout work, String reason) {
    var order = em.find(Order.class, work.orderId, LockModeType.PESSIMISTIC_WRITE);
    var current = em.find(ExternalCheckout.class, work.orderId, LockModeType.PESSIMISTIC_WRITE);
    if (current != null && current.state == work.state && current.processing
        && Objects.equals(current.nextCheckAt, work.nextCheckAt)) {
      current.reviewReason = reason;
      finish(order, current, State.REVIEW, Instant.now());
    }
  }

  public void complete(ExternalCheckout work, State next, BigDecimal cost, String reference,
      Instant expires, TransactionCreated payment, List<ExternalTicketAdapter.IssuedTicket> tickets) {
    var order = em.find(Order.class, work.orderId, LockModeType.PESSIMISTIC_WRITE);
    var current = em.find(ExternalCheckout.class, work.orderId, LockModeType.PESSIMISTIC_WRITE);
    if (current == null || current.state != work.state || !current.processing
        || !Objects.equals(current.nextCheckAt, work.nextCheckAt)) {
      return;
    }
    if (cost != null) current.providerTotal = cost;
    if (reference != null) current.providerOrderRef = reference;
    if (expires != null) current.reservationExpiresAt = expires;
    if (payment != null) {
      order.setTPayPaymentId(payment.transactionId);
      order.setTPayPaymentStatement(payment.title);
      order.setTPayPaymentUrl(payment.transactionPaymentUrl);
    }
    if (next == State.ISSUED) {
      registerTickets(current, tickets);
    }
    finish(order, current, next, Instant.now());
  }

  public boolean paymentNotification(Order order, boolean success, Map<String, String> callback) {
    var checkout = em.find(ExternalCheckout.class, order.getId(), LockModeType.PESSIMISTIC_WRITE);
    if (checkout == null || !order.getTicketProviderCode().equals(checkout.selection.providerCode)) {
      return false;
    }
    Instant now = Instant.now();
    if (!success) {
      if (checkout.state == State.REFUND_PENDING || checkout.state == State.REFUNDED) return true;
      checkout.reviewReason = "CHARGEBACK";
      finish(order, checkout, State.REVIEW, now);
      return true;
    }
    // The signed target amount and paid amount must both match the order.
    String currency = callback.get("tr_currency");
    Integer amount = minorAmount(callback.get("tr_amount"));
    Integer paid = minorAmount(callback.get("tr_paid"));
    if (amount == null || paid == null || (currency != null && !"PLN".equals(currency))) {
      return false;
    }
    if (checkout.paidAt != null) {
      return true;
    }
    checkout.paidAt = now;
    checkout.paidMinor = paid;
    if ("CHARGEBACK".equals(checkout.reviewReason)) {
      finish(order, checkout, State.REVIEW, now);
      return true;
    }
    if (amount != checkout.retailTotalMinor || paid != checkout.retailTotalMinor
        || checkout.state != State.AWAITING_PAYMENT || checkout.reservationExpiresAt == null
        || !checkout.reservationExpiresAt.isAfter(now)) {
      checkout.reviewReason = amount != checkout.retailTotalMinor || paid != checkout.retailTotalMinor
          ? "PAYMENT_AMOUNT_MISMATCH" : "PAYMENT_OUTSIDE_RESERVATION";
      finish(order, checkout, State.REVIEW, now);
    } else {
      finish(order, checkout, State.PAID, now);
    }
    return true;
  }

  private void registerTickets(ExternalCheckout current, List<ExternalTicketAdapter.IssuedTicket> tickets) {
    if (tickets == null || tickets.size() != current.quantity) {
      throw new IllegalArgumentException("Provider returned an unexpected number of tickets");
    }
    var refs = new HashSet<String>();
    var codes = new HashSet<String>();
    for (var item : tickets) {
      if (item.reference() == null || item.reference().isBlank() || item.reference().length() > 255
          || item.accessCode() == null || item.accessCode().isBlank() || item.accessCode().length() > 255
          || !refs.add(item.reference()) || !codes.add(item.accessCode())) {
        throw new IllegalArgumentException("Invalid or duplicate issued ticket");
      }
    }
    for (var item : tickets) {
      var ticket = new ExternalIssuedTicket();
      ticket.providerCode = current.selection.providerCode;
      ticket.environment = current.selection.environment;
      ticket.ticketRef = item.reference();
      ticket.orderId = current.orderId;
      ticket.accessCode = item.accessCode();
      ticket.seatLabel = item.seatLabel();
      em.persist(ticket);
    }
    // The existing customer ticket view reads this projection.
    em.find(OrderEntry.class, current.orderEntryId)
        .setNumbers(new ArrayList<>(tickets.stream().map(ExternalTicketAdapter.IssuedTicket::accessCode).toList()));
  }

  private void finish(Order order, ExternalCheckout checkout, State next, Instant now) {
    if (next == State.REVIEW && checkout.reviewReason == null) {
      checkout.reviewReason = "CHECK_" + checkout.state.name();
    }
    if (next == State.REVIEW && checkout.state == State.ISSUED) {
      em.find(OrderEntry.class, checkout.orderEntryId).setNumbers(new ArrayList<>());
    }
    if (next == State.ISSUED) checkout.reviewReason = null;
    boolean firstCheck = checkout.state == State.RESERVE && next == State.WAITING_RESERVATION;
    if (next != checkout.state) {
      checkout.updatedAt = now;
    }
    checkout.state = next;
    checkout.processing = false;
    checkout.nextCheckAt = switch (next) {
      case AWAITING_PAYMENT -> checkout.reservationExpiresAt;
      case WAITING_RESERVATION -> firstCheck ? now.plusSeconds(1) : now.plus(POLL_DELAY);
      case WAITING_TICKETS -> now.plus(POLL_DELAY);
      default -> now;
    };
    switch (next) {
      case ISSUED -> order.setStatus(Order.Status.CONFIRMED);
      case REVIEW -> order.setStatus(Order.Status.PROBLEM);
      case REJECTED, EXPIRED -> order.setStatus(Order.Status.CANCELLED);
      default -> { }
    }
  }

  static Integer minorAmount(String value) {
    try {
      if (value == null || !value.matches("[0-9]{1,10}(\\.[0-9]{1,2})?")) {
        return null;
      }
      return new BigDecimal(value).movePointRight(2).intValueExact();
    } catch (ArithmeticException exception) {
      return null;
    }
  }

  static void validatePurchase(ExternalTicketSelection selection, int quantity, ExternalPurchaseData purchase,
      ExternalTicketAdapter.PurchaseDetails details) {
    var required = new java.util.TreeMap<String, String>();
    details.regulations().forEach(rule -> required.put(rule.reference(), rule.version()));
    var seats = details.seats().stream().map(ExternalTicketAdapter.Seat::reference).toList();
    if (quantity < details.minimumQuantity() || quantity > details.maximumQuantity()
        || !required.equals(purchase.acceptedRegulations())
        || (selection.numbered && (purchase.places().size() != quantity || !seats.containsAll(purchase.places())))
        || (!selection.numbered && !purchase.places().isEmpty())) {
      throw new ConflictingException("Dostępność, miejsca lub regulaminy uległy zmianie. Odśwież wybór biletu.");
    }
  }

  private boolean validRequest(ExternalCheckoutRequest request) {
    return request != null && request.ticketRef != null && request.requestKey != null
        && request.acceptsTerms
        && request.quantity > 0 && request.quantity <= 20 && request.priceMinor > 0
        && request.details != null && validPart(request.details.getEmail())
        && request.details.getEmail().matches("[^\\s@]+@[^\\s@]+")
        && validPart(request.details.getFirstName()) && validPart(request.details.getLastName());
  }

  private boolean validPart(String value) {
    return value != null && !value.isBlank() && value.length() <= 255;
  }

  private CheckoutView view(Order order, ExternalCheckout checkout) {
    String url = checkout.state == State.AWAITING_PAYMENT
        && checkout.reservationExpiresAt != null && checkout.reservationExpiresAt.isAfter(Instant.now())
        ? order.getTPayPaymentUrl() : null;
    return new CheckoutView(order.getHash(), checkout.state.name(), url);
  }

  public record CheckoutView(String orderHash, String checkoutStatus, String redirectUrl) {}
}
