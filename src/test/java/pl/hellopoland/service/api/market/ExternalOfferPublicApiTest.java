package pl.hellopoland.service.api.market;

import org.junit.Test;
import pl.hellopoland.bo.*;
import pl.hellopoland.config.SightEventPagedCollectionConfig;
import pl.hellopoland.config.SightPagedCollectionConfig;
import pl.hellopoland.dto.*;
import pl.hellopoland.enums.LanguageVersion;
import pl.hellopoland.externaltickets.ExternalOfferOptions;
import pl.hellopoland.service.*;
import pl.hellopoland.util.PagedEntityCollection;
import pl.hellopoland.util.Translated;
import java.time.Instant;
import java.util.*;
import static org.junit.Assert.*;

public class ExternalOfferPublicApiTest {
  @Test public void publicOfferListReturnsHtAndExternalOffersWithTheirOwnPrices() throws Exception {
    var fixture = new Fixture();
    var api = new SightEventServiceMarketAPI();
    inject(api, "service", fixture.offers); inject(api, "tagService", fixture.tags);
    var result = api.getList(new SightEventPagedCollectionConfig());
    assertEquals(List.of(1L, 2L), result.items.stream().map(dto -> dto.id).toList());
    assertEquals(Integer.valueOf(1500), List.copyOf(result.items).get(1).minPrice);
    assertNull(List.copyOf(result.items).get(1).ticketPoolDefinitions);
  }

  @Test public void publicObjectContainsTheExternalOfferInsteadOfFilteringItOutForMissingHtPools() throws Exception {
    var fixture = new Fixture();
    var api = new SightServiceMarketAPI();
    inject(api, "service", fixture.sights); inject(api, "sightEventService", fixture.offers);
    inject(api, "tagService", fixture.tags); inject(api, "translationService", fixture.translations);
    var result = api.get(20L, null);
    assertEquals(List.of(1L, 2L), result.sightEvents.stream().map(dto -> dto.id).toList());
    assertEquals(Integer.valueOf(1500), result.minPrice);
    assertEquals(Integer.valueOf(1500), result.sightEvents.get(1).minPrice);
  }

  @Test public void publicSearchIncludesAnObjectWithItsImportedExternalOffer() throws Exception {
    var fixture = new Fixture();
    var api = new SearchServiceMarketAPI();
    inject(api, "seService", fixture.offers); inject(api, "sightService", fixture.sights);
    inject(api, "tService", fixture.translations); inject(api, "tagService", fixture.tags);
    inject(api, "userService", new UserService() { @Override public User getLoggedUser() { return null; } });
    var result = api.search(new SightEventPagedCollectionConfig(), null, null);
    assertEquals(1, result.sights.size());
    var sight = result.sights.iterator().next();
    assertEquals(List.of(1L, 2L), sight.sightEvents.stream().map(dto -> dto.id).toList());
    assertEquals(Integer.valueOf(1500), sight.minPrice);
  }

  private static void inject(Object target, String name, Object value) throws Exception {
    Class<?> type = target instanceof SightEventService ? SightEventService.class : target.getClass();
    var field = type.getDeclaredField(name); field.setAccessible(true); field.set(target, value);
  }

  private static class Fixture {
    final Sight parent = new Sight();
    final List<SightEvent> models = new ArrayList<>();
    final SightEventService offers;
    final SightService sights = new SightService() {
      @Override public Sight get(Long id) { return parent; }
      @Override public PagedEntityCollection<Sight> getList(SightPagedCollectionConfig config, LanguageVersion lang) {
        return new PagedEntityCollection<>(List.of(), config);
      }
    };
    final TagService tags = new TagService() {
      @Override public void markPromotionalForActiveCampaigns(Collection<Tag> values) {}
      @Override public List<SightEventTag> getForSights(Collection<Sight> values) { return List.of(); }
    };
    final TranslationService translations = new TranslationService() {
      @Override public <T extends Translated> T translateEntity(T value, LanguageVersion lang) { return value; }
      @Override public <T extends Translated> List<T> translateEntities(Collection<T> values, LanguageVersion lang) { return new ArrayList<>(values); }
    };
    Fixture() throws Exception {
      var owner = new Partner(); owner.setId(100L); owner.setName("Partner HP");
      parent.setId(20L); parent.setName("Obiekt HP"); parent.setPartner(owner); parent.setPublished(true);
      parent.setDefaultLanguage(LanguageVersion.PL_PL); parent.setAvailableLanguageVersions(Set.of(LanguageVersion.PL_PL));
      for (long id : new long[]{1L, 2L}) {
        var offer = new SightEvent(); offer.setId(id); offer.setName(id == 1 ? "Bilet HT" : "Bilet Biledo");
        offer.setSight(parent); offer.setPartner(owner); offer.setPublished(true); offer.setAvailable(true);
        offer.setTicketProviderCode(id == 1 ? "HELLOTICKET" : "BILEDO");
        offer.setDefaultLanguage(LanguageVersion.PL_PL); offer.setAvailableLanguageVersions(Set.of(LanguageVersion.PL_PL));
        models.add(offer);
      }
      parent.setSightEvents(models);
      offers = new SightEventService() {
        @Override public PagedEntityCollection<SightEvent> getList(SightEventPagedCollectionConfig config) {
          return new PagedEntityCollection<>(models, config);
        }
        @Override public void fetchTicketPoolDefinitions(Collection<SightEvent> source, List<SightEventDTO> dtos, boolean deleted, boolean replace) {
          dtos.stream().filter(dto -> dto.id == 1L).forEach(dto -> {
            var pool = new TicketPoolDefinitionDTO(); pool.poolType = TicketPoolTypeDTO.STANDARD;
            pool.visibleOnPortal = true; pool.isCyclic = true; pool.startDate = new Date(System.currentTimeMillis()+60000);
            dto.ticketPoolDefinitions = List.of(pool); dto.minPrice = 6000;
          });
        }
      };
      inject(offers, "externalOptions", new ExternalOfferOptions() {
        @Override public Map<Long, Integer> minimumPrices(Collection<Long> ids, Instant from, Instant until) {
          return ids.contains(2L) ? Map.of(2L, 1500) : Map.of();
        }
      });
    }
  }
}
