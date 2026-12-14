package pl.hellopoland.externaltickets;

import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import pl.hellopoland.bo.SightEvent;
import pl.hellopoland.bo.TicketProvider;
import pl.hellopoland.exception.notfound.ResourceNotFoundException;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Stateless
public class ExternalOfferOptions {
  @PersistenceContext
  EntityManager em;
  @Inject
  ExternalTicketAdapters adapters;

  public List<ExternalTicketOption> syncCandidates() {
    return em.createQuery("""
        select opt from ExternalTicketOption opt, SightEvent offer
        where offer.id = opt.offerId and offer.ticketProviderCode = opt.selection.providerCode
          and offer.ticketProviderCode <> :ht and offer.published = true
          and opt.enabled = true and opt.selection.entryAt > :now
          and offer.active = true and offer.blocked = false
        order by opt.selection.entryAt
        """, ExternalTicketOption.class).setParameter("ht", TicketProvider.HELLOTICKET)
        .setParameter("now", Instant.now())
        .getResultList();
  }

  public void updateAvailability(long offerId, String providerCode, boolean available) {
    em.createQuery("""
        update SightEvent offer set offer.available = :available
        where offer.id = :offerId and offer.ticketProviderCode = :provider
          and offer.ticketProviderCode <> :ht
          and offer.active = true and offer.published = true and offer.blocked = false
        """).setParameter("available", available).setParameter("offerId", offerId)
        .setParameter("provider", providerCode).setParameter("ht", TicketProvider.HELLOTICKET)
        .executeUpdate();
  }

  public void recordBatch(List<ExternalTicketOption> candidates, String state, Instant checked) {
    em.createQuery("""
        update ExternalTicketOption opt set opt.syncStatus = :status, opt.syncedAt = :checked
        where opt.id in :ids and opt.enabled = true and opt.selection.entryAt > :now
          and opt.selection.providerCode = :provider
        """).setParameter("status",state).setParameter("checked",checked).setParameter("now",Instant.now())
        .setParameter("ids",candidates.stream().map(opt -> opt.id).toList())
        .setParameter("provider",candidates.getFirst().selection.providerCode).executeUpdate();
  }

  public void recordSync(ExternalTicketOption candidate, String state) {
    em.createQuery("""
        update ExternalTicketOption opt set opt.syncStatus = :status, opt.syncedAt = :now
        where opt.id = :id and opt.selection.providerCode = :provider and opt.enabled = :enabled
        """).setParameter("status", state).setParameter("now", Instant.now())
        .setParameter("id", candidate.id).setParameter("provider", candidate.selection.providerCode)
        .setParameter("enabled", candidate.enabled).executeUpdate();
  }

  public void clearOffersWithoutCurrentOptions() {
    em.createQuery("""
        update SightEvent offer set offer.available = false
        where offer.ticketProviderCode <> :ht and offer.available = true
          and not exists (select opt.id from ExternalTicketOption opt
            where opt.offerId = offer.id and opt.selection.providerCode = offer.ticketProviderCode
              and opt.enabled = true and opt.selection.entryAt > :now)
        """).setParameter("ht", TicketProvider.HELLOTICKET).setParameter("now", Instant.now())
        .executeUpdate();
  }

  public List<TicketOptionView> options(long offerId) {
    var offer = em.find(SightEvent.class, offerId);
    return options(offer);
  }

  public OfferCheckoutView externalCheckout(long offerId) {
    var offer = em.find(SightEvent.class, offerId);
    if (offer == null || !offer.isAccessible() || offer.getTicketProviderCode() == null
        || TicketProvider.HELLOTICKET.equals(offer.getTicketProviderCode())) {
      return null;
    }
    return new OfferCheckoutView(offer.getTicketProviderCode(), options(offer));
  }

  public ExternalTicketAdapter.PurchaseDetails purchaseDetails(UUID ticketRef) {
    var option = em.find(ExternalTicketOption.class, ticketRef);
    if (option == null || !option.enabled || !option.hasCurrentAvailability(Instant.now())) {
      throw new ResourceNotFoundException();
    }
    var offer = em.find(SightEvent.class, option.offerId);
    if (offer == null || !offer.isAccessible() || !offer.isAvailable()
        || !option.selection.providerCode.equals(offer.getTicketProviderCode())) throw new ResourceNotFoundException();
    return adapters.find(option.selection.providerCode)
        .filter(adapter -> adapter.canSell(option.selection.environment)).orElseThrow(ResourceNotFoundException::new)
        .purchaseDetails(option.selection);
  }

  private List<TicketOptionView> options(SightEvent offer) {
    if (offer == null || !offer.isAccessible() || !offer.isAvailable()) {
      return List.of();
    }
    var adapter = adapters.find(offer.getTicketProviderCode());
    if (adapter.isEmpty()) {
      return List.of();
    }
    return em.createQuery("""
        select opt from ExternalTicketOption opt where opt.offerId = :offerId
          and opt.selection.providerCode = :provider and opt.enabled = true
          and opt.syncStatus = 'AVAILABLE'
          and opt.syncedAt > :freshSince
          and opt.selection.entryAt > :now order by opt.selection.entryAt, opt.ticketName
        """, ExternalTicketOption.class).setParameter("offerId", offer.getId())
        .setParameter("provider", offer.getTicketProviderCode()).setParameter("now", Instant.now())
        .setParameter("freshSince", Instant.now().minus(ExternalTicketOption.MAX_SYNC_AGE))
        .getResultList().stream().filter(opt -> adapter.get().canSell(opt.selection.environment))
        .map(opt -> new TicketOptionView(opt.id, opt.selection.providerCode,
            opt.selection.entryAt.toString(), opt.ticketName, opt.retailPriceMinor, opt.selection.numbered))
        .toList();
  }

  public Map<Long, Integer> minimumPrices(Collection<Long> offerIds, Instant from, Instant until) {
    if (offerIds.isEmpty()) {
      return Map.of();
    }
    var query = em.createQuery("""
        select opt from ExternalTicketOption opt, SightEvent offer
        where offer.id = opt.offerId and opt.offerId in :ids and opt.enabled = true
          and opt.syncStatus = 'AVAILABLE'
          and opt.syncedAt > :freshSince
          and offer.ticketProviderCode = opt.selection.providerCode and offer.available = true
          and opt.selection.entryAt >= :from and opt.selection.entryAt < :until
        """, ExternalTicketOption.class);
    return query.setParameter("ids", offerIds).setParameter("from", from).setParameter("until", until)
        .setParameter("freshSince", Instant.now().minus(ExternalTicketOption.MAX_SYNC_AGE))
        .getResultList().stream().filter(opt -> adapters.find(opt.selection.providerCode)
            .filter(adapter -> adapter.canSell(opt.selection.environment)).isPresent())
        .collect(Collectors.toMap(opt -> opt.offerId, opt -> opt.retailPriceMinor, Math::min));
  }

  public record TicketOptionView(UUID ticketRef, String provider, String entryAt,
                                 String name, int priceMinor, boolean numbered) {}

  public record OfferCheckoutView(String provider, List<TicketOptionView> options) {}
}
