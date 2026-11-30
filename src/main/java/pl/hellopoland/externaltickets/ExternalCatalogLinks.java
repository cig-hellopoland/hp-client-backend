package pl.hellopoland.externaltickets;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import pl.hellopoland.bo.Partner;
import pl.hellopoland.bo.Sight;
import pl.hellopoland.dto.LocationDTO;
import pl.hellopoland.dto.SightDTO;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.service.SightService;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;

import static pl.hellopoland.enums.LanguageVersion.PL_PL;

@Stateless
@RolesAllowed({"root", "admin"})
public class ExternalCatalogLinks {
  @PersistenceContext
  EntityManager em;
  @Inject
  SightService sights;
  @Inject ExternalCatalogConflicts conflicts;

  public Link partner(String provider, String env, String reference, Long hpId, String name, String email, String reviewToken) {
    ExternalCatalogConflicts.lockImports(em);
    Long saved = linkedPartner(provider, env, reference);
    if (saved != null) {
      if (hpId != null && !hpId.equals(saved)) {
        throw new ConflictingException("Instytucja ma już inne powiązanie z partnerem HP.");
      }
      var target = em.find(Partner.class, saved);
      if (target.isBlocked()) throw new ConflictingException("Powiązany partner HP jest zablokowany.");
      return new Link(saved, target.getName());
    }
    if (hpId == null) conflicts.requireReviewed(conflicts.partners(provider, env, reference, name, email, null), reviewToken);
    Partner partner = hpId == null ? createPartner(name, email) : em.find(Partner.class, hpId);
    if (partner == null || partner.isBlocked()) throw new ConflictingException("Wybierz istniejącego, niezablokowanego partnera HP.");
    var count = em.createNativeQuery("""
        insert into external_partner_link(provider_code, environment, partner_ref, partner_id)
        values (:provider, :env, :externalRef, :hp)
        on conflict do nothing
        """).setParameter("provider", provider).setParameter("env", env)
        .setParameter("externalRef", reference).setParameter("hp", partner.getId()).executeUpdate();
    if (count != 1) throw new ConflictingException("Powiązanie już zapisano. Odśwież dane.");
    return new Link(partner.getId(), partner.getName());
  }

  public Link venue(String provider, String env, String partnerRef, String venueRef,
      Long hpId, String name, String city, String street, String reviewToken) {
    return venue(provider, env, partnerRef, venueRef, hpId, name, city, street, null, reviewToken);
  }

  public Link venue(String provider, String env, String partnerRef, String venueRef,
      Long hpId, String name, String city, String street, String description, String reviewToken) {
    ExternalCatalogConflicts.lockImports(em);
    Long partnerId = linkedPartner(provider, env, partnerRef);
    if (partnerId == null) throw new ConflictingException("Najpierw powiąż partnera HP.");
    Long saved = linkedVenue(provider, env, partnerRef, venueRef);
    if (saved != null) {
      if (hpId != null && !hpId.equals(saved)) {
        throw new ConflictingException("Miejsce ma już inne powiązanie z obiektem HP.");
      }
      var target = em.find(Sight.class, saved);
      if (!target.isActive() || target.isBlocked() || target.getPartner() == null
          || !partnerId.equals(target.getPartner().getId())) throw new ConflictingException("Powiązany obiekt HP wymaga sprawdzenia.");
      return new Link(saved, target.getName());
    }
    var partner = em.find(Partner.class, partnerId);
    if (partner == null || partner.isBlocked()) throw new ConflictingException("Partner HP jest niedostępny.");
    Sight sight;
    if (hpId == null) {
      conflicts.requireReviewed(conflicts.venues(provider, env, partnerRef, venueRef, name, city, street, null), reviewToken);
      var dto = new SightDTO();
      dto.name = requireText(name, "miejsce");
      dto.published = false;
      dto.generalAdmission = false;
      dto.defaultLanguage = PL_PL.getLanuage();
      dto.location = new LocationDTO();
      dto.location.city = city;
      dto.location.street = street;
      dto.description = ExternalCatalogContent.description(description);
      sight = sights.create(dto, partner);
    } else {
      sight = em.find(Sight.class, hpId);
    }
    if (sight == null || !sight.isActive() || sight.isBlocked() || sight.getPartner() == null || !partnerId.equals(sight.getPartner().getId())) {
      throw new ConflictingException("Obiekt musi należeć do powiązanego partnera HP.");
    }
    var count = em.createNativeQuery("""
        insert into external_venue_link(provider_code, environment, partner_ref, venue_ref, sight_id)
        values (:provider, :env, :partnerRef, :venueRef, :hp)
        on conflict do nothing
        """).setParameter("provider", provider).setParameter("env", env).setParameter("partnerRef", partnerRef)
        .setParameter("venueRef", venueRef).setParameter("hp", sight.getId()).executeUpdate();
    if (count != 1) throw new ConflictingException("Powiązanie już zapisano. Odśwież dane.");
    return new Link(sight.getId(), sight.getName());
  }

  private Long linkedPartner(String provider, String env, String ref) {
    var rows = em.createNativeQuery("""
        select partner_id from external_partner_link
        where provider_code=:provider and environment=:env and partner_ref=:ref
        """).setParameter("provider", provider).setParameter("env", env).setParameter("ref", ref)
        .getResultList();
    return rows.isEmpty() ? null : ((Number) rows.getFirst()).longValue();
  }

  public void assertTarget(String provider, String env, String partnerRef, String venueRef, long sightId) {
    var sight = em.find(Sight.class, sightId);
    if (sight == null || sight.getPartner() == null) {
      throw new ConflictingException("Wybierz istniejący obiekt z przypisanym partnerem HP.");
    }
    Long partner = linkedPartner(provider, env, partnerRef);
    Long venue = venueRef == null ? null : linkedVenue(provider, env, partnerRef, venueRef);
    if ((partner != null && !partner.equals(sight.getPartner().getId()))
        || (venue != null && !venue.equals(sightId))) {
      throw new ConflictingException("Wybrany obiekt jest niezgodny z zapisanym powiązaniem Biledo.");
    }
  }

  public void requireLinkedTarget(String provider, String env, String partnerRef, String venueRef, long sightId) {
    if (linkedPartner(provider, env, partnerRef) == null || venueRef == null
        || !Long.valueOf(sightId).equals(linkedVenue(provider, env, partnerRef, venueRef))) {
      throw new ConflictingException("Najpierw powiąż partnera i obiekt z katalogiem dostawcy.");
    }
    assertTarget(provider, env, partnerRef, venueRef, sightId);
  }

  private Long linkedVenue(String provider, String env, String partner, String venue) {
    var rows = em.createNativeQuery("""
        select sight_id from external_venue_link
        where provider_code=:provider and environment=:env and partner_ref=:partner and venue_ref=:venue
        """).setParameter("provider", provider).setParameter("env", env).setParameter("partner", partner)
        .setParameter("venue", venue).getResultList();
    return rows.isEmpty() ? null : ((Number) rows.getFirst()).longValue();
  }

  private Partner createPartner(String name, String email) {
    String buyerEmail = requireText(email, "adres e-mail");
    if (!buyerEmail.matches("[^\\s@]+@[^\\s@]+")) {
      throw new ConflictingException("Podaj poprawny adres e-mail partnera.");
    }
    var existing = em.createQuery("select p.id from Partner p where lower(p.email) = lower(:email)", Long.class)
        .setParameter("email", buyerEmail).setMaxResults(1).getResultList();
    if (!existing.isEmpty()) throw new ConflictingException("Partner z tym e-mailem już istnieje. Wybierz jego ID.");
    var partner = new Partner();
    partner.setName(requireText(name, "nazwa partnera"));
    partner.setEmail(buyerEmail);
    partner.setCreated(LocalDateTime.now());
    partner.setAvailableLanguageVersions(new HashSet<>(Set.of(PL_PL)));
    em.persist(partner);
    em.flush();
    return partner;
  }

  private String requireText(String value, String field) {
    if (value == null || value.isBlank() || value.strip().length() > 255) {
      throw new ConflictingException("Uzupełnij pole " + field + ".");
    }
    return value.strip();
  }

  public record Link(Long id, String name) {}
}
