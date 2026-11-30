package pl.hellopoland.service;

import org.junit.Test;
import pl.hellopoland.bo.Sight;
import pl.hellopoland.bo.SightEvent;
import pl.hellopoland.dto.SightEventDTO;
import pl.hellopoland.dto.TicketPoolDefinitionDTO;
import pl.hellopoland.dto.TicketPoolTypeDTO;
import pl.hellopoland.externaltickets.ExternalOfferOptions;

import java.time.Instant;
import java.util.*;
import static org.junit.Assert.*;

public class ExternalOfferMarketVisibilityTest {
  @Test
  public void keepsBiledoAndAnotherProviderWithoutHtPoolsAndPreservesHtPoolRules() {
    var fixture = new Fixture();
    fixture.prices = Map.of(1L, 1500, 2L, 2500);
    var biledo = dto(1); var future = dto(2); var ht = dto(3); var hiddenHt = dto(4);
    ht.ticketPoolDefinitions = List.of(standardPool());
    ht.minPrice = 6000; ht.minDiscountPrice = 5000;
    var result = fixture.service.filterAvailableOnPortal(
        List.of(offer(1, "BILEDO"), offer(2, "NEXT_PROVIDER"), offer(3, "HELLOTICKET"), offer(4, "HELLOTICKET")),
        List.of(biledo, future, ht, hiddenHt), null, null);
    assertEquals(List.of(biledo, future, ht), result);
    assertEquals(Integer.valueOf(1500), biledo.minPrice);
    assertEquals(Integer.valueOf(2500), future.minPrice);
    assertNull(biledo.minDiscountPrice);
    assertNull(biledo.ticketPoolDefinitions);
    assertEquals(Integer.valueOf(6000), ht.minPrice);
    assertEquals(Integer.valueOf(5000), ht.minDiscountPrice);
    assertEquals(1, fixture.calls);
    assertEquals(Set.of(1L, 2L), new HashSet<>(fixture.ids));
  }

  @Test
  public void unavailableExternalVariantsNeverFallBackToHtEvenIfADtoContainsHtPools() {
    var fixture = new Fixture();
    var dto = dto(1); dto.ticketPoolDefinitions = List.of(standardPool());
    dto.minPrice = 9999; dto.minDiscountPrice = 9000;
    assertTrue(fixture.service.filterAvailableOnPortal(List.of(offer(1, "BILEDO")), List.of(dto), null, null).isEmpty());
    assertNull(dto.minPrice);
    assertNull(dto.minDiscountPrice);
  }

  @Test
  public void unpublishedBlockedOrUnavailableOffersAndObjectsCannotReachTheExternalPriceLookup() {
    var fixture = new Fixture();
    fixture.prices = Map.of(1L, 1000, 2L, 1000, 3L, 1000, 4L, 1000, 5L, 1000);
    var unpublished = offer(1, "BILEDO"); unpublished.setPublished(false);
    var blocked = offer(2, "BILEDO"); blocked.setBlocked(true);
    var inactive = offer(3, "BILEDO"); inactive.setActive(false);
    var unavailable = offer(4, "BILEDO"); unavailable.setAvailable(false);
    var hiddenParent = offer(5, "BILEDO"); hiddenParent.getSight().setPublished(false);
    assertTrue(fixture.service.filterAvailableOnPortal(List.of(unpublished, blocked, inactive, unavailable, hiddenParent),
        List.of(dto(1), dto(2), dto(3), dto(4), dto(5)), null, null).isEmpty());
    assertEquals(0, fixture.calls);
  }

  @Test
  public void externalPriceWindowIncludesTheSelectedWarsawEndDayAcrossDst() {
    var fixture = new Fixture();
    var from = Instant.parse("2030-03-30T12:00:00Z");
    fixture.service.filterAvailableOnPortal(List.of(offer(1, "BILEDO")), List.of(dto(1)),
        Date.from(from), Date.from(Instant.parse("2030-03-31T12:00:00Z")));
    assertEquals(from, fixture.from);
    assertEquals(Instant.parse("2030-03-31T22:00:00Z"), fixture.until);
  }

  @Test
  public void pastStartIsClampedToNowAndAnInvalidRangeReturnsNoExternalOffers() {
    var fixture = new Fixture();
    Instant before = Instant.now();
    fixture.service.filterAvailableOnPortal(List.of(offer(1, "BILEDO")), List.of(dto(1)),
        Date.from(Instant.parse("2000-01-01T00:00:00Z")), null);
    assertFalse(fixture.from.isBefore(before));
    assertFalse(fixture.from.isAfter(Instant.now()));
    fixture.calls = 0;
    assertTrue(fixture.service.filterAvailableOnPortal(List.of(offer(1, "BILEDO")), List.of(dto(1)),
        Date.from(Instant.parse("2030-02-03T12:00:00Z")), Date.from(Instant.parse("2030-02-01T12:00:00Z"))).isEmpty());
    assertEquals(0, fixture.calls);
  }

  @Test
  public void anHtOnlyListingDoesNotReadExternalPricesAndHandlesEmptyResults() {
    var fixture = new Fixture();
    var dto = dto(1); dto.ticketPoolDefinitions = List.of(standardPool());
    assertEquals(List.of(dto), fixture.service.filterAvailableOnPortal(List.of(offer(1, "HELLOTICKET")), List.of(dto), null, null));
    assertEquals(0, fixture.calls);
    assertTrue(fixture.service.filterAvailableOnPortal(List.of(), null, null, null).isEmpty());
  }

  private static SightEvent offer(long id, String provider) {
    var sight = new Sight(); sight.setId(20L); sight.setPublished(true);
    var offer = new SightEvent(); offer.setId(id); offer.setSight(sight);
    offer.setTicketProviderCode(provider); offer.setPublished(true); offer.setAvailable(true);
    return offer;
  }
  private static SightEventDTO dto(long id) { var dto = new SightEventDTO(); dto.id = id; return dto; }
  private static TicketPoolDefinitionDTO standardPool() {
    var pool = new TicketPoolDefinitionDTO(); pool.poolType = TicketPoolTypeDTO.STANDARD;
    pool.visibleOnPortal = true; pool.isCyclic = true; pool.startDate = new Date(System.currentTimeMillis() + 60_000);
    return pool;
  }
  private static class Fixture {
    final SightEventService service = new SightEventService();
    Map<Long, Integer> prices = Map.of();
    Collection<Long> ids;
    Instant from, until;
    int calls;
    Fixture() {
      service.externalOptions = new ExternalOfferOptions() {
        @Override public Map<Long, Integer> minimumPrices(Collection<Long> requested, Instant start, Instant end) {
          calls++; ids = requested; from = start; until = end;
          var result = new HashMap<Long, Integer>();
          requested.forEach(id -> { if (prices.containsKey(id)) result.put(id, prices.get(id)); });
          return result;
        }
      };
    }
  }
}
