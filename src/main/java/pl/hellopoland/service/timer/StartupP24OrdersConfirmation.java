package pl.hellopoland.service.timer;

import pl.hellopoland.bo.Order.Status;
import pl.hellopoland.bo.Portal;
import pl.hellopoland.bo.TicketProvider;

import jakarta.annotation.PostConstruct;
import jakarta.ejb.DependsOn;
import jakarta.ejb.Singleton;
import jakarta.ejb.Startup;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;

@Startup
@Singleton
@DependsOn({"Configuration", "DbFiller"})
public class StartupP24OrdersConfirmation {
  private final Logger logger = System.getLogger(this.getClass().getName());

  @PersistenceContext
  EntityManager em;

  @PostConstruct
  @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
  public void processingOrdersConfirmation() {
    try {
      var review = ordersToReview(Instant.now());
      for (Long id : review) {
        logger.log(Level.WARNING, "HT ticket numbers need review, orderId=" + id);
      }
      logger.log(Level.INFO, "HT startup audit completed, review=" + review.size());
    } catch (RuntimeException e) {
      logger.log(Level.ERROR, "HT startup audit failed", e);
    }
  }

  // HT /buy can issue tickets and send mail. Missing local codes do not prove a failed sale.
  // Shared purchases and external providers have their own recovery workers.
  List<Long> ordersToReview(Instant now) {
    return em.createQuery("""
        select distinct o.id from Order o
        join o.entries s
        left join s.entries d
        left join d.entries e
        left join e.numbers code
        where o.status = :confirmed and o.date >= :since and o.date < :until
          and o.purchaseId is null and (d.id is null or d.deleted = false)
          and (o.ticketProviderCode is null or o.ticketProviderCode = :ht)
          and s.sightEvent.portal.type = :portal
        group by o.id, e.id, e.quantity
        having e.id is null or e.quantity is null or e.quantity <= 0
          or count(code) <> e.quantity or count(distinct nullif(trim(code), '')) <> e.quantity
        order by o.id
        """, Long.class)
        .setParameter("confirmed", Status.CONFIRMED)
        .setParameter("since", Date.from(now.minus(5, ChronoUnit.HOURS)))
        .setParameter("until", Date.from(now))
        .setParameter("ht", TicketProvider.HELLOTICKET)
        .setParameter("portal", Portal.Type.HELLOTICKET_CLOUD_1)
        .getResultList();
  }

}
