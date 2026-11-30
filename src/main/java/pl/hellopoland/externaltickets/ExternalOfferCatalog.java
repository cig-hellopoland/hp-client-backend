package pl.hellopoland.externaltickets;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import jakarta.persistence.*;
import pl.hellopoland.bo.Sight;
import pl.hellopoland.bo.SightEvent;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.service.SightEventService;
import java.util.*;

/** Stable supplier identity, including events which do not have a sellable term yet. */
@Stateless
@RolesAllowed({"root", "admin"})
public class ExternalOfferCatalog {
  @PersistenceContext EntityManager em;
  @Inject SightEventService offers;
  @Inject ExternalCatalogConflicts conflicts;

  public record Result(long offerId, boolean createdOffer) {}

  public Result ensure(long sightId, Long selectedId, String name, ExternalTicketSelection source,
      String description, String reviewToken) {
    ExternalCatalogConflicts.lockImports(em);
    if (source == null || source.providerCode == null || source.providerCode.isBlank()
        || pl.hellopoland.bo.TicketProvider.HELLOTICKET.equals(source.providerCode)
        || source.environment == null || source.partnerRef == null || source.eventRef == null) {
      throw new ConflictingException("Wybierz tożsamość oferty dostawcy zewnętrznego.");
    }
    var sight = em.find(Sight.class, sightId, LockModeType.PESSIMISTIC_WRITE);
    if (sight == null || !sight.isActive() || sight.isBlocked() || sight.getPartner() == null
        || sight.getPartner().isBlocked()) throw new ConflictingException("Wybierz aktywny obiekt i partnera HP.");
    if (name == null || name.isBlank() || name.strip().length() > 255) {
      throw new ConflictingException("Podaj nazwę oferty do 255 znaków.");
    }
    var ids = identityQuery("select offer_id from external_offer_link where " + identity(), source).getResultList();
    var legacy = identityQuery("select distinct offer_id from external_ticket_option where " + identity(), source)
        .getResultList();
    var targets = new HashSet<Long>();
    ids.forEach(id -> targets.add(((Number) id).longValue()));
    legacy.forEach(id -> targets.add(((Number) id).longValue()));
    if (targets.size() > 1) throw new ConflictingException("Wydarzenie ma kilka powiązań HP. Wyjaśnij je przed importem.");
    Long linked = targets.isEmpty() ? null : targets.iterator().next();
    if (linked != null && selectedId != null && !linked.equals(selectedId)) {
      throw new ConflictingException("Wydarzenie ma już inne powiązanie z ofertą HP.");
    }
    Long target = linked != null ? linked : selectedId;
    if (target == null) {
      conflicts.requireReviewed(conflicts.offers(sightId, name.strip(), source, null), reviewToken);
    }
    var offer = target == null ? offers.createExternalDraft(sight, name.strip(), source.providerCode, description)
        : em.find(SightEvent.class, target, LockModeType.PESSIMISTIC_WRITE);
    if (offer == null || !offer.isActive() || offer.isBlocked() || offer.getSight() == null
        || !Objects.equals(offer.getSight().getId(), sightId)
        || !Objects.equals(offer.getTicketProviderCode(), source.providerCode)) {
      throw new ConflictingException("Oferta musi należeć do tego obiektu i dostawcy.");
    }
    if (ids.isEmpty()) {
      var other = identityQuery("select offer_id from external_offer_link where offer_id=:id and not ("
          + identity() + ")", source).setParameter("id", offer.getId()).getResultList();
      var options = identityQuery("select offer_id from external_ticket_option where offer_id=:id and not ("
          + identity() + ")", source).setParameter("id", offer.getId()).getResultList();
      if (!other.isEmpty() || !options.isEmpty()) {
        throw new ConflictingException("Oferta jest już powiązana z innym wydarzeniem, obiektem lub środowiskiem.");
      }
      identityQuery("""
          insert into external_offer_link(provider_code,environment,partner_ref,event_ref,venue_ref,offer_id)
          values (:provider,:env,:partner,:event,:venue,:id)
          """, source).setParameter("id", offer.getId()).executeUpdate();
    }
    return new Result(offer.getId(), target == null);
  }

  private static String identity() {
    return "provider_code=:provider and environment=:env and partner_ref=:partner and event_ref=:event"
        + " and coalesce(venue_ref,'')=:venue";
  }

  private Query identityQuery(String sql, ExternalTicketSelection source) {
    return em.createNativeQuery(sql).setParameter("provider", source.providerCode)
        .setParameter("env", source.environment).setParameter("partner", source.partnerRef)
        .setParameter("event", source.eventRef).setParameter("venue", Objects.toString(source.venueRef, ""));
  }
}
