package pl.hellopoland.externaltickets;

import jakarta.ejb.Stateless;
import jakarta.persistence.LockModeType;
import pl.hellopoland.bo.Order;
import pl.hellopoland.bo.OrderEntry;
import pl.hellopoland.exception.notfound.ResourceNotFoundException;
import pl.hellopoland.service.ServiceSuperclass;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static pl.hellopoland.externaltickets.ExternalCheckout.State.ISSUED;

@Stateless
public class ExternalTicketDelivery extends ServiceSuperclass {
  public List<Long> awaitingDelivery() {
    return em.createQuery("""
        select c.orderId from ExternalCheckout c, Order o
          where c.orderId = o.id and c.state = :issued and c.deliveryAttemptedAt is null
            and o.details.email is not null
          order by c.orderId
        """, Long.class).setParameter("issued", ISSUED).setMaxResults(20).getResultList();
  }

  public Delivery claim(long id) {
    var checkout = em.find(ExternalCheckout.class, id, LockModeType.PESSIMISTIC_WRITE);
    if (checkout == null || checkout.state != ISSUED || checkout.deliveryAttemptedAt != null) {
      return null;
    }
    checkout.deliveryAttemptedAt = Instant.now();
    return prepare(checkout);
  }

  public Delivery prepareCopy(String hash) {
    var checkout = issuedForCopy(hash);
    checkout.deliveryAttemptedAt = Instant.now();
    return prepare(checkout);
  }

  public Delivery prepareAddressCopy(String hash, String recipient) {
    // A one-off copy must not consume the buyer's scheduled delivery or change its status.
    var original = prepare(issuedForCopy(hash));
    return new Delivery(original.orderId(), recipient, original.url(), "", original.transaction(),
        original.unitPriceMinor(), original.sandbox(), original.document());
  }

  private ExternalCheckout issuedForCopy(String hash) {
    var checkout = em.createQuery("""
        select c from ExternalCheckout c, Order o
        where c.orderId = o.id and o.hash = :hash and c.state = :issued
          and o.status = :confirmed and o.ticketProviderCode = c.selection.providerCode
        """, ExternalCheckout.class).setParameter("hash", hash).setParameter("issued", ISSUED)
        .setParameter("confirmed", Order.Status.CONFIRMED)
        .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList().stream().findFirst()
        .orElseThrow(ResourceNotFoundException::new);
    return checkout;
  }

  private Delivery prepare(ExternalCheckout checkout) {
    if (checkout.deliveryToken == null) {
      checkout.deliveryToken = UUID.randomUUID();
    }
    var order = em.find(Order.class, checkout.orderId);
    String api = properties.getProperty("base.url").replaceAll("/+$", "");
    var entry = em.find(OrderEntry.class, checkout.orderEntryId);
    var buyer = order.getDetails();
    var name = java.util.stream.Stream.of(buyer.getFirstName(), buyer.getLastName())
        .filter(part -> part != null && !part.isBlank()).map(String::strip)
        .collect(java.util.stream.Collectors.joining(" "));
    return new Delivery(checkout.orderId, buyer.getEmail(),
        api + "/market/orders/external/tickets/" + checkout.deliveryToken, name,
        order.getTPayPaymentId(), entry.getUnitPrice(), "sandbox".equals(checkout.selection.environment),
        document(checkout, entry));
  }

  public void delivered(long id) {
    var checkout = em.find(ExternalCheckout.class, id);
    if (checkout != null && checkout.state == ISSUED) {
      checkout.deliverySentAt = Instant.now();
    }
  }

  public TicketDocument document(UUID token) {
    var checkout = em.createQuery("""
        from ExternalCheckout where deliveryToken = :token and state = :issued
        """, ExternalCheckout.class).setParameter("token", token).setParameter("issued", ISSUED)
        .getResultList().stream().findFirst().orElseThrow(ResourceNotFoundException::new);
    return document(checkout, em.find(OrderEntry.class, checkout.orderEntryId));
  }

  private TicketDocument document(ExternalCheckout checkout, OrderEntry entry) {
    var issued = em.createQuery("""
        from ExternalIssuedTicket t where t.orderId = :id and t.providerStatus = 'sold' order by t.ticketRef
        """, ExternalIssuedTicket.class).setParameter("id", checkout.orderId).getResultList();
    var codes = issued.stream().map(ticket -> ticket.accessCode).toList();
    if (codes.isEmpty()) {
      throw new ResourceNotFoundException();
    }
    var seats = new java.util.HashMap<String, String>();
    for (var ticket : issued) {
      if (ticket.seatLabel != null && !ticket.seatLabel.isBlank()) seats.put(ticket.accessCode, ticket.seatLabel);
    }
    return new TicketDocument(entry.getDateEntry().getSightEntry().getSightEvent().getName(),
        entry.getName(), checkout.selection.entryAt, codes, java.util.Map.copyOf(seats));
  }

  public java.util.Map<String, String> labels(long orderId) {
    var result = new java.util.HashMap<String, String>();
    em.createQuery("from ExternalIssuedTicket where orderId = :id and providerStatus = 'sold'", ExternalIssuedTicket.class)
        .setParameter("id", orderId).getResultList().stream().filter(ticket -> ticket.seatLabel != null)
        .forEach(ticket -> result.put(ticket.accessCode, ticket.seatLabel));
    return result;
  }

  public OrderDetails inspect(String hash) {
    var checkout = em.createQuery("""
        select c from ExternalCheckout c, Order o where c.orderId = o.id and o.hash = :hash
        """, ExternalCheckout.class).setParameter("hash", hash).getResultList().stream().findFirst()
        .orElseThrow(ResourceNotFoundException::new);
    String mail = checkout.deliverySentAt != null ? "SENT"
        : checkout.deliveryAttemptedAt != null ? "REVIEW" : "PENDING";
    return new OrderDetails(checkout.selection.providerCode, checkout.providerOrderRef,
        checkout.state.name(), checkout.paidAt != null, mail, checkout.reviewReason,
        checkout.selection.environment, checkout.paidMinor, checkout.retailTotalMinor);
  }

  public record Delivery(long orderId, String email, String url, String buyerName, String transaction,
                         int unitPriceMinor, boolean sandbox, TicketDocument document) {}
  public record TicketDocument(String offer, String variant, Instant entry, List<String> codes, java.util.Map<String, String> labels) {
    public TicketDocument(String offer, String variant, Instant entry, List<String> codes) {
      this(offer, variant, entry, codes, java.util.Map.of());
    }
  }
  public record OrderDetails(String provider, String providerOrderRef, String state, boolean paid, String delivery,
                             String reviewReason, String environment, Integer paidMinor, int totalMinor) {}
}
