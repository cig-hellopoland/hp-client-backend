package pl.hellopoland.service.api.market;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import pl.hellopoland.config.SightEventPagedCollectionConfig;
import pl.hellopoland.dto.SightEventDTO;
import pl.hellopoland.rest.dto.PagedCollection;
import pl.hellopoland.service.SightEventService;
import static org.junit.Assert.*;

public class PersonalizedSightEventsTest {
  @Test public void fillsAnImmutableEmptyResultAfterVisibilityFiltering() {
    var original = new SightEventService().filterAvailableOnPortal(List.of(), List.of(), null, null);
    var fallback = List.of(offer(640));
    var result = service(original, fallback, 6).getPersonalized(config());
    assertEquals(fallback, List.copyOf(result.items));
    assertTrue(original.isEmpty());
  }

  @Test public void fillsAPartialImmutableResultWithoutMutatingTheOriginalOrLosingExclusions() {
    var original = List.of(offer(100)); var fallback = List.of(offer(640));
    var result = service(original, fallback, 5).getPersonalized(config());
    assertEquals(List.of(original.getFirst(), fallback.getFirst()), List.copyOf(result.items));
    assertEquals(1, original.size());
  }

  @Test public void keepsACompleteResultWithoutRequestingExtraOffers() {
    var original = List.of(offer(1), offer(2), offer(3), offer(4), offer(5), offer(6));
    var result = service(original, List.of(), -1).getPersonalized(config());
    assertEquals(original, List.copyOf(result.items));
  }

  private SightEventServiceMarketAPI service(List<SightEventDTO> original,
      List<SightEventDTO> fallback, int expectedMissing) {
    return new SightEventServiceMarketAPI() {
      @Override public PagedCollection<SightEventDTO> getList(SightEventPagedCollectionConfig config) {
        return new PagedCollection<>(original, config);
      }
      @Override public Collection<SightEventDTO> fetchRandomOfNumberAndWithout(
          SightEventPagedCollectionConfig config, Collection<SightEventDTO> excluded) {
        assertEquals(Integer.valueOf(expectedMissing), config.getPageSize());
        assertEquals(Set.of(591L), config.getExcludedIds());
        assertEquals(original, List.copyOf(excluded));
        return fallback;
      }
    };
  }

  private SightEventPagedCollectionConfig config() {
    var config = new SightEventPagedCollectionConfig(); config.setPageSize(6);
    config.setSameCategorySightEventIds(Set.of(591L)); return config;
  }

  private SightEventDTO offer(long id) { var dto = new SightEventDTO(); dto.id = id; return dto; }
}
