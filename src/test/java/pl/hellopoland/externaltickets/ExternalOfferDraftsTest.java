package pl.hellopoland.externaltickets;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.Test;
import pl.hellopoland.bo.Partner;
import pl.hellopoland.bo.Sight;
import pl.hellopoland.bo.SightEvent;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.service.SightEventService;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;

import static org.junit.Assert.*;

public class ExternalOfferDraftsTest {
  @Test
  public void savesDisabledOptionAndReusesExistingOfferWithoutDuplicate() {
    var parent = new Sight();
    parent.setId(10L);
    parent.setActive(true);
    parent.setPartner(new Partner());
    var offer = new SightEvent();
    offer.setId(11L);
    offer.setActive(true);
    offer.setSight(parent);
    offer.setTicketProviderCode("BILEDO");
    var options = new ArrayList<ExternalTicketOption>();
    var service = new ExternalOfferDrafts();
    service.em = (EntityManager) Proxy.newProxyInstance(getClass().getClassLoader(),
        new Class<?>[]{EntityManager.class}, (proxy, method, args) -> switch (method.getName()) {
          case "find" -> args[0] == Sight.class ? parent : offer;
          case "createQuery" -> Proxy.newProxyInstance(getClass().getClassLoader(),
              new Class<?>[]{TypedQuery.class}, (query, operation, parameters) ->
                  operation.getName().equals("getResultList") ? new ArrayList<>(options) : query);
          case "createNativeQuery" -> Proxy.newProxyInstance(getClass().getClassLoader(),
              new Class<?>[]{jakarta.persistence.Query.class}, (query, operation, parameters) ->
                  operation.getName().equals("getSingleResult") ? 1 : query);
          case "persist" -> {
            options.add((ExternalTicketOption) args[0]);
            yield null;
          }
          default -> throw new AssertionError(method);
        });
    var offerService = new SightEventService() {
      @Override
      public SightEvent createExternalDraft(Sight sight, String name, String provider, String description) {
        assertSame(parent, sight);
        assertEquals("BILEDO", provider);
        offer.setDescription(ExternalCatalogContent.description(description));
        return offer;
      }
    };
    var reviewService = new ExternalCatalogConflicts() {
      @Override public Review offers(long sightId, String name, ExternalTicketSelection selection, String search) {
        return new Review(java.util.List.of(), "reviewed", null, false);
      }
    };
    service.catalog = new ExternalOfferCatalog() {
      @Override public Result ensure(long sightId, Long selectedId, String name, ExternalTicketSelection selection,
          String description, String reviewToken) {
        boolean created = options.isEmpty() && selectedId == null;
        if (created) {
          reviewService.requireReviewed(reviewService.offers(sightId, name, selection, null), reviewToken);
          offerService.createExternalDraft(parent, name, selection.providerCode, description);
        }
        return new Result(offer.getId(), created);
      }
    };
    var first = new ExternalTicketSelection("BILEDO", "sandbox", "p", "e", "v",
        "term1", "place", "variant", Instant.parse("2027-01-01T10:00:00Z"));
    var second = new ExternalTicketSelection("BILEDO", "sandbox", "p", "e", "v",
        "term2", "place", "variant", Instant.parse("2027-01-02T10:00:00Z"));

    try {
      service.addVariant(10, "Wystawa", 4900, first, "Normalny");
      fail("A new offer must require a current duplicate review");
    } catch (ConflictingException expected) { assertTrue(options.isEmpty()); }
    var newOffer = service.addVariant(10, null, "Wystawa", 4900, first, "Normalny", "reviewed", "Pierwszy opis");
    var repeated = service.addVariant(10, "Wystawa", 4900, first, "Normalny");
    service.addVariant(10, null, "Wystawa", 4900, first, "Normalny", null, "Opis zmieniony u dostawcy");
    assertEquals("Pierwszy opis", offer.getDescription());
    offer.setPublished(true);
    var laterTerm = service.addVariant(10, "Wystawa", 4900, second, "Normalny");

    assertTrue(newOffer.createdOffer());
    assertEquals(newOffer.ticketRef(), repeated.ticketRef());
    assertFalse(repeated.createdVariant());
    assertEquals(newOffer.offerId(), laterTerm.offerId());
    assertFalse(laterTerm.createdOffer());
    assertEquals(2, options.size());
    assertFalse(options.getFirst().enabled);
    try {
      service.addVariant(10, "Wystawa", 5100, first, "Normalny");
      fail("A repeated import must not silently replace the retail price");
    } catch (ConflictingException expected) {
      assertEquals(4900, options.getFirst().retailPriceMinor);
    }
  }
}
