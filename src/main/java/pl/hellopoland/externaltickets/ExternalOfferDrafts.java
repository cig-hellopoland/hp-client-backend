package pl.hellopoland.externaltickets;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import pl.hellopoland.bo.Sight;
import pl.hellopoland.bo.SightEvent;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.exception.notfound.ResourceNotFoundException;
import pl.hellopoland.service.SightEventService;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Stateless
@RolesAllowed({"root", "admin"})
public class ExternalOfferDrafts {
  @PersistenceContext
  EntityManager em;
  @Inject
  SightEventService offers;
  @Inject ExternalCatalogConflicts conflicts;

  public Result addVariant(long sightId, String offerName, int priceMinor,
      ExternalTicketSelection selection, String variantName) {
    return addVariant(sightId, null, offerName, priceMinor, selection, variantName);
  }

  public Result addVariant(long sightId, Long selectedOfferId, String offerName, int priceMinor,
      ExternalTicketSelection selection, String variantName) {
    return addVariant(sightId, selectedOfferId, offerName, priceMinor, selection, variantName, null);
  }

  public Result addVariant(long sightId, Long selectedOfferId, String offerName, int priceMinor,
      ExternalTicketSelection selection, String variantName, String reviewToken) {
    return addVariant(sightId, selectedOfferId, offerName, priceMinor, selection, variantName, reviewToken, null);
  }

  public Result addVariant(long sightId, Long selectedOfferId, String offerName, int priceMinor,
      ExternalTicketSelection selection, String variantName, String reviewToken, String description) {
    ExternalCatalogConflicts.lockImports(em);
    // Serialize imports for the same parent, including the first import with no offer yet.
    Sight sight = em.find(Sight.class, sightId, LockModeType.PESSIMISTIC_WRITE);
    if (sight == null) {
      throw new ResourceNotFoundException();
    }
    if (!sight.isActive() || sight.getPartner() == null) {
      throw new ConflictingException("Wybierz aktywny obiekt przypisany do partnera w HP.");
    }
    List<ExternalTicketOption> existing = em.createQuery("""
        select opt from ExternalTicketOption opt, SightEvent offer
        where offer.id = opt.offerId and offer.sight.id = :sightId
          and offer.ticketProviderCode = :provider and opt.selection.providerCode = :provider
          and opt.selection.environment = :environment and opt.selection.partnerRef = :partner
          and opt.selection.eventRef = :event and coalesce(opt.selection.venueRef, '') = :venue
          and offer.active = true
        """, ExternalTicketOption.class)
        .setParameter("sightId", sightId).setParameter("provider", selection.providerCode)
        .setParameter("environment", selection.environment).setParameter("partner", selection.partnerRef)
        .setParameter("event", selection.eventRef).setParameter("venue", Objects.toString(selection.venueRef, ""))
        .getResultList();
    var offerIds = existing.stream().map(opt -> opt.offerId).distinct().toList();
    if (offerIds.size() > 1) {
      throw new ConflictingException("To wydarzenie jest już powiązane z kilkoma ofertami obiektu.");
    }
    if (selectedOfferId != null && !offerIds.isEmpty() && !selectedOfferId.equals(offerIds.getFirst())) {
      throw new ConflictingException("To wydarzenie jest już powiązane z inną ofertą HP.");
    }
    if (selectedOfferId != null && existing.isEmpty() && !em.createQuery(
        "select opt.id from ExternalTicketOption opt where opt.offerId = :id", UUID.class)
        .setParameter("id", selectedOfferId).setMaxResults(1).getResultList().isEmpty()) {
      throw new ConflictingException("Oferta wskazuje już inne wydarzenie lub miejsce dostawcy.");
    }
    for (var opt : existing) {
      if (selection.termRef.equals(opt.selection.termRef) && selection.variantRef.equals(opt.selection.variantRef)
          && selection.numbered == opt.selection.numbered
          && (selection.numbered ? Objects.equals(selection.placeGroupRef, opt.selection.placeGroupRef)
              : selection.placeRef.equals(opt.selection.placeRef))) {
        if (!selection.entryAt.equals(opt.selection.entryAt)
            || priceMinor != opt.retailPriceMinor) {
          throw new ConflictingException("Ten wariant jest już zapisany z inną ceną, miejscem lub terminem.");
        }
        if (selection.capacityLimited != opt.selection.capacityLimited
            || !Objects.equals(selection.placeGroupRef, opt.selection.placeGroupRef)) {
          opt.selection = selection.copy();
          opt.enabled = false;
          opt.syncStatus = null;
          opt.syncedAt = null;
        }
        return new Result(opt.offerId, opt.id, false, false, opt.enabled);
      }
    }

    boolean createdOffer = offerIds.isEmpty() && selectedOfferId == null;
    if (createdOffer) conflicts.requireReviewed(conflicts.offers(sightId, offerName, selection, null), reviewToken);
    SightEvent offer = createdOffer ? offers.createExternalDraft(sight, offerName, selection.providerCode, description)
        : em.find(SightEvent.class, selectedOfferId != null ? selectedOfferId : offerIds.getFirst(),
            LockModeType.PESSIMISTIC_WRITE);
    if (offer == null || !offer.isActive() || offer.isBlocked()
        || offer.getSight() == null || !sight.getId().equals(offer.getSight().getId())
        || !selection.providerCode.equals(offer.getTicketProviderCode())) {
      throw new ConflictingException("Wariant można dodać do aktywnej oferty właściwego dostawcy i obiektu.");
    }
    var option = new ExternalTicketOption();
    option.id = UUID.randomUUID();
    option.offerId = offer.getId();
    option.selection = selection.copy();
    option.ticketName = variantName;
    option.retailPriceMinor = priceMinor;
    option.enabled = false;
    em.persist(option);
    return new Result(offer.getId(), option.id, createdOffer, true, false);
  }

  public VariantView update(long offerId, UUID ticketRef, int priceMinor, boolean enabled, String provider) {
    var offer = em.find(SightEvent.class, offerId, LockModeType.PESSIMISTIC_WRITE);
    var option = em.find(ExternalTicketOption.class, ticketRef, LockModeType.PESSIMISTIC_WRITE);
    if (offer == null || option == null || !option.offerId.equals(offerId)
        || !provider.equals(offer.getTicketProviderCode())
        || !provider.equals(option.selection.providerCode)) {
      throw new ResourceNotFoundException();
    }
    if (priceMinor <= 0 || (enabled && !option.selection.entryAt.isAfter(java.time.Instant.now()))) {
      throw new ConflictingException("Podaj dodatnią cenę i aktualny termin wariantu.");
    }
    option.retailPriceMinor = priceMinor;
    option.enabled = enabled;
    option.syncStatus = null;
    option.syncedAt = null;
    return variantView(offer, option);
  }

  public VariantView inspect(long offerId, UUID ticketRef, String provider) {
    var offer = em.find(SightEvent.class, offerId);
    var option = em.find(ExternalTicketOption.class, ticketRef);
    if (offer == null || option == null || !option.offerId.equals(offerId)
        || !provider.equals(offer.getTicketProviderCode())
        || !provider.equals(option.selection.providerCode)) {
      throw new ResourceNotFoundException();
    }
    return variantView(offer, option);
  }

  private VariantView variantView(SightEvent offer, ExternalTicketOption option) {
    return new VariantView(option.id, option.ticketName, option.selection.entryAt.toString(),
        option.retailPriceMinor, option.enabled,
        offer.isPublished(), option.syncStatus, option.syncedAt == null ? null : option.syncedAt.toString());
  }

  public record VariantView(UUID ticketRef, String name, String entryAt, int priceMinor, boolean enabled,
                            boolean published, String syncStatus, String checkedAt) {}

  public List<VariantView> variants(long offerId, String provider) {
    var offer = em.find(SightEvent.class, offerId);
    if (offer == null || !provider.equals(offer.getTicketProviderCode())) {
      throw new ResourceNotFoundException();
    }
    return em.createQuery("""
        from ExternalTicketOption opt where opt.offerId = :id and opt.selection.providerCode = :provider
        order by opt.selection.entryAt, opt.ticketName
        """, ExternalTicketOption.class).setParameter("id", offerId).setParameter("provider", provider)
        .getResultList().stream().map(option -> variantView(offer, option)).toList();
  }

  public boolean publish(long offerId, String provider, boolean published) {
    var offer = em.find(SightEvent.class, offerId, LockModeType.PESSIMISTIC_WRITE);
    if (offer == null || !offer.isActive() || !provider.equals(offer.getTicketProviderCode())) {
      throw new ResourceNotFoundException();
    }
    if (published) {
      boolean currentVariant = !em.createQuery("""
          select opt.id from ExternalTicketOption opt where opt.offerId = :id and opt.enabled = true
            and opt.selection.providerCode = :provider and opt.selection.entryAt > :now
          """, UUID.class).setParameter("id", offerId).setParameter("provider", provider)
          .setParameter("now", java.time.Instant.now()).setMaxResults(1).getResultList().isEmpty();
      if (!currentVariant || offer.getSight() == null || !offer.getSight().isAccessible() || offer.isBlocked()) {
        throw new ConflictingException("Opublikuj obiekt w HP i włącz co najmniej jeden aktualny wariant.");
      }
    }
    offer.setPublished(published);
    if (!published) offer.setAvailable(false);
    return offer.isPublished();
  }

  public record Result(long offerId, UUID ticketRef, boolean createdOffer, boolean createdVariant, boolean enabled) {}
}
