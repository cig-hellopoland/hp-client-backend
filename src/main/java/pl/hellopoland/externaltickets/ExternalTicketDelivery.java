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
    var checkout = em.createQuery("""
        select c from ExternalCheckout c, Order o
        where c.orderId = o.id and o.hash = :hash and c.state = :issued
        """, ExternalCheckout.class).setParameter("hash", hash).setParameter("issued", ISSUED)
        .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList().stream().findFirst()
        .orElseThrow(ResourceNotFoundException::new);
    checkout.deliveryAttemptedAt = Instant.now();
    return prepare(checkout);
  }

  private Delivery prepare(ExternalCheckout checkout) {
    if (checkout.deliveryToken == null) {
      checkout.deliveryToken = UUID.randomUUID();
    }
    var order = em.find(Order.class, checkout.orderId);
    String api = properties.getProperty("base.url").replaceAll("/+$", "");
    return new Delivery(checkout.orderId, order.getDetails().getEmail(),
        api + "/market/orders/external/tickets/" + checkout.deliveryToken);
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
    var entry = em.find(OrderEntry.class, checkout.orderEntryId);
    var issued = em.createQuery("""
        from ExternalIssuedTicket t where t.orderId = :id and t.providerStatus = 'sold' order by t.ticketRef
        """, ExternalIssuedTicket.class).setParameter("id", checkout.orderId).getResultList();
    var codes = issued.stream().map(ticket -> ticket.accessCode).toList();
    if (codes.isEmpty()) {
      throw new ResourceNotFoundException();
    }
    return new TicketDocument(entry.getDateEntry().getSightEntry().getSightEvent().getName(),
        entry.getName(), checkout.selection.entryAt, codes, labels(checkout.orderId));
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

  public record Delivery(long orderId, String email, String url) {}
  public record TicketDocument(String offer, String variant, Instant entry, List<String> codes, java.util.Map<String, String> labels) {
    public TicketDocument(String offer, String variant, Instant entry, List<String> codes) {
      this(offer, variant, entry, codes, java.util.Map.of());
    }
  }
  public record OrderDetails(String provider, String providerOrderRef, String state, boolean paid, String delivery,
                             String reviewReason, String environment, Integer paidMinor, int totalMinor) {}
}
