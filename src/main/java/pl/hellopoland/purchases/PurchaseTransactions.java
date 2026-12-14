package pl.hellopoland.purchases;

import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import jakarta.persistence.LockModeType;
import pl.hellopoland.bo.*;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.exception.notfound.ResourceNotFoundException;
import pl.hellopoland.externaltickets.ExternalCheckoutRequest;
import pl.hellopoland.externaltickets.ExternalCheckoutTransactions;
import pl.hellopoland.rest.JsonbConfig;
import pl.hellopoland.rest.dto.OrderIRO;
import pl.hellopoland.service.OrderService;
import pl.hellopoland.service.ServiceSuperclass;
import pl.hellopoland.tpay.dto.TransactionCreated;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Stateless
public class PurchaseTransactions extends ServiceSuperclass {
  @Inject OrderService orders;
  @Inject ExternalCheckoutTransactions external;

  // Explicit local EJB permissions: a guest can reach these through PurchaseService.
  @PermitAll
  public View start(PurchaseRequest request) {
    validate(request);
    String fingerprint = fingerprint(request);
    Purchase previous = byKey(request.requestKey);
    if (previous != null) return existing(request, fingerprint, previous);
    Purchase purchase = new Purchase();
    purchase.id = UUID.randomUUID(); purchase.requestKey = request.requestKey;
    purchase.fingerprint = fingerprint;
    var user = getLoggedUser(); purchase.userId = user == null ? null : user.getId();
    purchase.detailsJson = JsonbConfig.getInstance().toJson(request.details);
    purchase.state = "PREPARING"; purchase.createdAt = Instant.now(); purchase.nextCheckAt = purchase.createdAt;
    em.persist(purchase);
    var ht = request.entries.stream().filter(e -> e.ticketRef == null).toList();
    if (!ht.isEmpty()) {
      // This value must be explicitly aligned with ticket.booked.timeToBuy in HT.
      int hold = minutes("shared.checkout.helloticketHoldMinutes", 0);
      if (hold < minutes("shared.checkout.paymentMinutes", 20) + minutes("shared.checkout.marginMinutes", 10)) {
        throw new ConflictingException("Nie skonfigurowano wystarczającego czasu rezerwacji HelloTicket.");
      }
      var child = new OrderIRO(); child.entries = ht; child.details = copyDetails(purchase);
      add(purchase, orders.prepareForPurchase(child, purchase.id), "HT_PENDING");
    }
    int index = 0;
    Set<String> environments = new HashSet<>();
    for (var entry : request.entries) {
      if (entry.ticketRef == null) continue;
      var child = new ExternalCheckoutRequest();
      try { child.ticketRef = UUID.fromString(entry.ticketRef); }
      catch (IllegalArgumentException failure) { throw new ConflictingException("Nieprawidłowy bilet dostawcy."); }
      child.requestKey = UUID.nameUUIDFromBytes((purchase.id + ":" + index++).getBytes(StandardCharsets.UTF_8));
      child.quantity = entry.quantity; child.priceMinor = entry.price;
      child.acceptsTerms = request.acceptsTerms; child.details = copyDetails(purchase);
      child.selectedPlaces = entry.selectedPlaces; child.acceptedRegulations = entry.acceptedRegulations;
      String hash = external.startForPurchase(child, purchase.id).orderHash();
      Order order = em.createQuery("from Order where hash = :hash", Order.class)
          .setParameter("hash", hash).getSingleResult();
      add(purchase, order, "EXTERNAL");
      environments.add(external.purchasePart(order.getId()).environment());
    }
    if (environments.size() > 1) throw new ConflictingException("Nie można łączyć środowisk testowych i produkcyjnych.");
    if (!Set.of("sandbox", "production").containsAll(environments)) throw new ConflictingException("Nieobsługiwane środowisko dostawcy.");
    if (purchase.totalMinor <= 0) throw new ConflictingException("Nieprawidłowa kwota zakupu.");
    long expected = request.entries.stream().mapToLong(e -> (long) e.price * e.quantity).sum();
    if (expected != purchase.totalMinor) throw new ConflictingException("Cena koszyka uległa zmianie. Odśwież bilety.");
    em.flush();
    return view(purchase);
  }

  @PermitAll
  public View existing(PurchaseRequest request) {
    if (request == null || request.requestKey == null) return null;
    Purchase found = byKey(request.requestKey);
    return found == null ? null : existing(request, fingerprint(request), found);
  }

  private View existing(PurchaseRequest request, String fingerprint, Purchase purchase) {
    var user = getLoggedUser();
    if (!purchase.fingerprint.equals(fingerprint)
        || !Objects.equals(purchase.userId, user == null ? null : user.getId())) {
      throw new ConflictingException("Identyfikator zakupu dotyczy innych danych.");
    }
    return view(purchase);
  }

  private Purchase byKey(UUID key) {
    return em.createQuery("from Purchase where requestKey = :key", Purchase.class)
        .setParameter("key", key).getResultStream().findFirst().orElse(null);
  }

  private void add(Purchase purchase, Order order, String state) {
    PurchasePart part = new PurchasePart(); part.orderId = order.getId(); part.purchaseId = purchase.id;
    part.providerCode = order.getTicketProviderCode(); part.state = state;
    part.totalMinor = orders.purchaseTotal(order.getId());
    purchase.totalMinor = Math.addExact(purchase.totalMinor, part.totalMinor);
    em.persist(part);
  }

  static void validate(PurchaseRequest request) {
    if (request == null || request.requestKey == null || !request.acceptsTerms || request.details == null
        || request.details.getEmail() == null || !request.details.getEmail().matches("[^\\s@]+@[^\\s@]+")
        || request.entries == null || request.entries.isEmpty() || request.entries.size() > 20
        || request.entries.stream().anyMatch(e -> e == null || e.quantity == null || e.quantity <= 0
            || e.quantity > 1000 || e.price == null || e.price < 0 || (e.id == null) == (e.ticketRef == null)
            || e.id != null && e.date == null)) {
      throw new ConflictingException("Sprawdź koszyk, dane kupującego i akceptację regulaminu.");
    }
    if (request.promotionReservationToken != null && !request.promotionReservationToken.isBlank()) {
      throw new ConflictingException("Usuń kod promocyjny przed zakupem biletów zewnętrznych we wspólnym koszyku.");
    }
    if (request.details.getFirstName() == null || request.details.getFirstName().isBlank()
        || request.details.getLastName() == null || request.details.getLastName().isBlank()
        || request.details.getEmail().length() > 255 || request.details.getFirstName().length() > 255
        || request.details.getLastName().length() > 255) throw new ConflictingException("Uzupełnij dane kupującego.");
    if (request.entries.stream().mapToLong(e -> (long) e.price * e.quantity).sum() > Integer.MAX_VALUE)
      throw new ConflictingException("Wartość koszyka przekracza dozwolony limit.");
  }

  static String fingerprint(PurchaseRequest request) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(JsonbConfig.getInstance().toJson(request).getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
  }

  @PermitAll
  public View status(String hash) {
    Purchase purchase = find(hash);
    return purchase == null ? null : view(purchase);
  }

  @RolesAllowed({"root", "admin", "helpdesk_support"})
  public View refreshFulfilment(String hash) {
    Purchase found = find(hash);
    if (found == null) throw new ResourceNotFoundException();
    Purchase purchase = em.find(Purchase.class, found.id, LockModeType.PESSIMISTIC_WRITE);
    if (!purchase.processing && purchase.paymentAccepted && purchase.state.equals("REVIEW")
        && snapshots(purchase).stream().allMatch(p -> fulfilled(p.state()))) {
      purchase.state = "ISSUED"; purchase.reviewReason = null;
    }
    return view(purchase);
  }

  private Purchase find(String hash) {
    try { return em.find(Purchase.class, UUID.fromString(hash)); }
    catch (IllegalArgumentException | NullPointerException failure) { return null; }
  }

  @RolesAllowed(PurchaseWorker.ROLE)
  public List<UUID> due() {
    return em.createQuery("""
        select p.id from Purchase p where p.state in :states and p.nextCheckAt <= :now order by p.createdAt
        """, UUID.class).setParameter("states", List.of("PREPARING", "OPEN_PAYMENT", "OPENING_PAYMENT", "WAITING_PAYMENT", "FULFILLING"))
        .setParameter("now", Instant.now()).setMaxResults(20).getResultList();
  }

  @RolesAllowed(PurchaseWorker.ROLE)
  public Work claim(UUID id) {
    Purchase purchase = em.find(Purchase.class, id, LockModeType.PESSIMISTIC_WRITE);
    Instant now = Instant.now();
    if (purchase == null || purchase.nextCheckAt.isAfter(now)
        || !List.of("PREPARING", "OPEN_PAYMENT", "OPENING_PAYMENT", "WAITING_PAYMENT", "FULFILLING").contains(purchase.state)) return null;
    if (purchase.processing) {
      purchase.state = "REVIEW"; purchase.reviewReason = "WORK_INTERRUPTED"; purchase.processing = false;
      return null;
    }
    purchase.processing = true;
    purchase.nextCheckAt = now.plus(Duration.ofMinutes(2)).truncatedTo(ChronoUnit.MICROS);
    return work(purchase);
  }

  private Work work(Purchase purchase) {
    return new Work(purchase.id, purchase.state, purchase.nextCheckAt, purchase.totalMinor,
        copyDetails(purchase), snapshots(purchase), purchase.paymentDeadline);
  }

  private Purchase locked(Work work) {
    Purchase purchase = em.find(Purchase.class, work.id(), LockModeType.PESSIMISTIC_WRITE);
    return purchase != null && purchase.processing && work.lease().isAfter(Instant.now())
        && Objects.equals(purchase.nextCheckAt, work.lease()) ? purchase : null;
  }

  @RolesAllowed(PurchaseWorker.ROLE)
  public void review(Work work, String reason) {
    Purchase purchase = locked(work);
    if (purchase != null) { purchase.state = "REVIEW"; purchase.reviewReason = reason; release(purchase); }
  }

  @RolesAllowed(PurchaseWorker.ROLE)
  public void partStarting(Work work, long orderId, String phase) {
    Purchase purchase = locked(work);
    if (purchase == null) throw new IllegalStateException("Lost purchase lease");
    PurchasePart part = em.find(PurchasePart.class, orderId, LockModeType.PESSIMISTIC_WRITE);
    if (!List.of("HT_RESERVING", "HT_CONFIRMING").contains(phase)
        || part == null || !part.purchaseId.equals(work.id()) || !(phase.equals("HT_RESERVING")
        ? part.state.equals("HT_PENDING") : part.state.equals("HT_PAID"))) throw new IllegalStateException("Invalid purchase part");
    part.state = phase;
  }

  @RolesAllowed(PurchaseWorker.ROLE)
  public void partFinished(Work work, long orderId, Instant reservedAt) {
    Purchase purchase = locked(work);
    if (purchase == null) return;
    PurchasePart part = em.find(PurchasePart.class, orderId, LockModeType.PESSIMISTIC_WRITE);
    if (part == null || !part.purchaseId.equals(work.id())) throw new IllegalStateException("Invalid purchase part");
    if (part.state.equals("HT_RESERVING") && reservedAt != null) {
      part.state = "HT_READY";
      part.expiresAt = reservedAt.plus(Duration.ofMinutes(minutes("shared.checkout.helloticketHoldMinutes", 0)));
    } else if (part.state.equals("HT_CONFIRMING") && reservedAt == null) { part.state = "ISSUED"; }
    else throw new IllegalStateException("Unexpected part state");
    release(purchase);
  }

  @RolesAllowed(PurchaseWorker.ROLE)
  public void advance(Work work) {
    Purchase purchase = locked(work);
    if (purchase == null) return;
    List<Part> parts = snapshots(purchase);
    if (parts.stream().anyMatch(p -> List.of("REVIEW", "REJECTED", "EXPIRED", "CANCELLED").contains(p.state()))) {
      purchase.state = "REVIEW"; purchase.reviewReason = "SUPPLIER_REQUIRES_REVIEW";
    } else if (purchase.state.equals("PREPARING") && parts.stream().allMatch(p -> p.state().equals("HT_READY") || p.state().equals("AWAITING_PAYMENT"))) {
      Instant deadline = paymentDeadline(Instant.now(), parts, null, Map.of());
      if (deadline == null) { purchase.state = "REVIEW"; purchase.reviewReason = "RESERVATION_WINDOW_TOO_SHORT"; }
      else { purchase.paymentDeadline = deadline; purchase.state = "OPEN_PAYMENT"; }
    } else if (purchase.state.equals("FULFILLING") && parts.stream().allMatch(p -> fulfilled(p.state()))) {
      purchase.state = "ISSUED";
    } else if (purchase.state.equals("WAITING_PAYMENT") && !purchase.paymentDeadline.isAfter(Instant.now())) {
      purchase.state = "EXPIRED";
    }
    release(purchase);
  }

  // On the second check the provider can shorten an existing hold, never extend the HP deadline.
  static Instant paymentDeadline(Instant now, List<Part> parts, Instant previous, Map<Long,Instant> checked) {
    Duration window = Duration.ofMinutes(minutes("shared.checkout.paymentMinutes", 20));
    int margin = minutes("shared.checkout.marginMinutes", 10);
    boolean dynamic = parts.stream().anyMatch(p -> "BILEDO".equals(p.provider()));
    List<PurchasePolicy.Hold> holds = new ArrayList<>();
    for (Part part : parts) {
      boolean ht = TicketProvider.HELLOTICKET.equals(part.provider());
      if (!(ht ? "HT_READY" : "AWAITING_PAYMENT").equals(part.state()) || part.expiresAt() == null) return null;
      Instant expiry = part.expiresAt();
      if (previous != null && !ht) {
        Instant fresh = checked.get(part.orderId());
        if (fresh == null) return null;
        if (fresh.isBefore(expiry)) expiry = fresh;
      }
      int reserve = margin;
      if ("BILEDO".equals(part.provider())) {
        int fallback = "sandbox".equals(part.environment()) ? 3 : margin;
        reserve = minutes("shared.checkout.biledoMarginMinutes", fallback);
      }
      holds.add(new PurchasePolicy.Hold(expiry, Duration.ofMinutes(reserve)));
    }
    if (!dynamic) {
      if (previous == null) {
        return PurchasePolicy.deadline(now, holds.stream().map(PurchasePolicy.Hold::expiresAt).toList(),
            window, Duration.ofMinutes(margin));
      }
      return previous.isAfter(now.plusSeconds(120)) && holds.stream().allMatch(
          h -> !h.expiresAt().isBefore(previous.plus(h.margin()))) ? previous : null;
    }
    return PurchasePolicy.cappedDeadline(now, holds, window, previous);
  }

  @RolesAllowed(PurchaseWorker.ROLE)
  public Work beginPayment(Work work, Map<Long,Instant> checked) {
    Purchase purchase = locked(work);
    if (purchase == null || !purchase.state.equals("OPEN_PAYMENT")) throw new IllegalStateException("Payment already started");
    var parts = snapshots(purchase);
    Instant limit = purchase.paymentDeadline == null ? null
        : paymentDeadline(Instant.now(), parts, purchase.paymentDeadline, checked);
    if (limit == null) {
      purchase.state = "REVIEW";
      purchase.reviewReason = "RESERVATION_WINDOW_TOO_SHORT";
      purchase.paymentDeadline = null;
      release(purchase);
      return null;
    }
    purchase.paymentDeadline = limit;
    purchase.state = "OPENING_PAYMENT";
    return work(purchase);
  }

  @RolesAllowed(PurchaseWorker.ROLE)
  public void paymentOpened(Work work, TransactionCreated payment) {
    Purchase purchase = locked(work);
    if (purchase == null) return;
    if (!purchase.state.equals("OPENING_PAYMENT") || payment == null || payment.transactionId == null
        || payment.title == null || payment.transactionPaymentUrl == null
        || !payment.transactionPaymentUrl.startsWith("https://")) throw new IllegalStateException("Incomplete payment");
    purchase.paymentId = payment.transactionId; purchase.paymentStatement = payment.title;
    purchase.paymentUrl = payment.transactionPaymentUrl; purchase.state = "WAITING_PAYMENT";
    for (PurchasePart part : parts(purchase)) {
      Order order = em.find(Order.class, part.orderId, LockModeType.PESSIMISTIC_WRITE);
      order.setTPayPaymentId(payment.transactionId); order.setTPayPaymentStatement(payment.title);
      // Child orders never expose a separate payment link.
    }
    release(purchase);
  }

  // PurchaseService.ack verifies the Tpay signature before calling this local bean.
  @PermitAll
  public boolean notification(String hash, boolean success, Map<String,String> values) {
    Purchase found = find(hash);
    if (found == null) return false;
    Purchase purchase = em.find(Purchase.class, found.id, LockModeType.PESSIMISTIC_WRITE);
    if (!hash.equals(values.get("tr_crc")) || purchase.paymentStatement == null
        || !purchase.paymentStatement.equals(values.get("tr_id"))) return false;
    if (!success) {
      purchase.state = "REVIEW"; purchase.reviewReason = "CHARGEBACK"; purchase.paymentAccepted = false; release(purchase);
      for (PurchasePart part : parts(purchase)) {
        Order order = em.find(Order.class, part.orderId, LockModeType.PESSIMISTIC_WRITE);
        if (TicketProvider.HELLOTICKET.equals(part.providerCode)) order.setStatus(Order.Status.PROBLEM);
        else external.paymentNotification(order, false, values);
      }
      return true;
    }
    Integer target = amount(values.get("tr_amount")), paid = amount(values.get("tr_paid"));
    if (target == null || paid == null || values.get("tr_currency") != null && !values.get("tr_currency").equals("PLN")) return false;
    if (purchase.paidAt != null) return true;
    Instant now = Instant.now(); purchase.paidAt = now; purchase.paidMinor = paid;
    if (!purchase.state.equals("WAITING_PAYMENT") || !PurchasePolicy.accepted(purchase.totalMinor, target, paid, purchase.paymentDeadline, now)) {
      purchase.state = "REVIEW"; purchase.reviewReason = "PAYMENT_AMOUNT_OR_DEADLINE"; release(purchase); return true;
    }
    purchase.paymentAccepted = true; purchase.state = "FULFILLING";
    for (PurchasePart part : parts(purchase)) {
      Order order = em.find(Order.class, part.orderId, LockModeType.PESSIMISTIC_WRITE);
      if (TicketProvider.HELLOTICKET.equals(part.providerCode)) {
        if (!part.state.equals("HT_READY")) throw new IllegalStateException("Unreserved HelloTicket part");
        part.state = "HT_PAID";
      } else {
        // The parent amount is verified above. Allocate only this child's immutable retail value.
        String allocation = java.math.BigDecimal.valueOf(part.totalMinor, 2).toPlainString();
        if (!external.paymentNotification(order, true, Map.of("tr_amount", allocation, "tr_paid", allocation, "tr_currency", "PLN"))) {
          throw new IllegalStateException("Cannot record supplier payment allocation");
        }
      }
    }
    release(purchase); return true;
  }

  private static Integer amount(String text) {
    try { return text != null && text.matches("[0-9]{1,10}(\\.[0-9]{1,2})?")
        ? new java.math.BigDecimal(text).movePointRight(2).intValueExact() : null; }
    catch (ArithmeticException failure) { return null; }
  }

  private void release(Purchase purchase) {
    purchase.processing = false;
    purchase.nextCheckAt = switch (purchase.state) {
      case "WAITING_PAYMENT" -> purchase.paymentDeadline;
      case "PREPARING", "OPEN_PAYMENT" -> Instant.now().plusSeconds(1);
      default -> Instant.now().plusSeconds(10);
    };
  }

  private static boolean fulfilled(String state) {
    return List.of("ISSUED", "REFUNDED", "REFUND_PENDING").contains(state);
  }

  private List<PurchasePart> parts(Purchase purchase) {
    return em.createQuery("from PurchasePart where purchaseId = :id order by orderId", PurchasePart.class)
        .setParameter("id", purchase.id).getResultList();
  }

  private List<Part> snapshots(Purchase purchase) {
    return parts(purchase).stream().map(part -> {
      Order order = em.find(Order.class, part.orderId);
      if (TicketProvider.HELLOTICKET.equals(part.providerCode)) {
        String state = order.getStatus() == Order.Status.CONFIRMED ? "ISSUED"
            : order.getStatus() == Order.Status.CANCELLED ? "CANCELLED" : part.state;
        return new Part(part.orderId, order.getHash(), part.providerCode, state, part.totalMinor, part.expiresAt, null, null);
      }
      var detail = external.purchasePart(part.orderId);
      return new Part(part.orderId, order.getHash(), part.providerCode, detail.state(), part.totalMinor,
          detail.expiresAt(), detail.environment(), detail.reviewReason());
    }).toList();
  }

  private View view(Purchase purchase) {
    String url = purchase.state.equals("WAITING_PAYMENT") && purchase.paymentDeadline != null
        && purchase.paymentDeadline.isAfter(Instant.now()) ? purchase.paymentUrl : null;
    var parts = snapshots(purchase);
    String state = purchase.state;
    if (state.equals("ISSUED")) {
      if (parts.stream().allMatch(p -> p.state().equals("REFUNDED"))) state = "REFUNDED";
      else if (parts.stream().anyMatch(p -> p.state().equals("REFUND_PENDING"))) state = "REFUND_PENDING";
      else if (parts.stream().anyMatch(p -> p.state().equals("REFUNDED"))) state = "PARTIALLY_REFUNDED";
      else if (parts.stream().anyMatch(p -> List.of("REVIEW", "CANCELLED").contains(p.state()))) state = "REVIEW";
    }
    return new View(purchase.id.toString(), state, url, purchase.totalMinor,
        purchase.paymentDeadline, purchase.paidAt != null, purchase.paymentAccepted, purchase.reviewReason, parts);
  }

  private OrderDetails copyDetails(Purchase purchase) {
    return JsonbConfig.getInstance().fromJson(purchase.detailsJson, OrderDetails.class);
  }

  static int minutes(String key, int fallback) {
    String value = properties.getProperty(key);
    if (value == null) return fallback;
    try { int result = Integer.parseInt(value); if (result > 0 && result <= 1440) return result; }
    catch (NumberFormatException ignored) { }
    throw new IllegalStateException("Invalid checkout duration: " + key);
  }

  public record Part(long orderId, String orderHash, String provider, String state, int totalMinor,
                     Instant expiresAt, String environment, String reviewReason) {}
  public record View(String purchaseHash, String checkoutStatus, String redirectUrl, int totalMinor,
                     Instant paymentDeadline, boolean paid, boolean paymentAccepted, String reviewReason, List<Part> parts) {}
  public record Work(UUID id, String state, Instant lease, int totalMinor, OrderDetails details,
                     List<Part> parts, Instant paymentDeadline) {}
}
