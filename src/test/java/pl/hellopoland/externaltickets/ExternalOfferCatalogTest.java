package pl.hellopoland.externaltickets;

import jakarta.persistence.*;
import org.junit.Before;
import org.junit.Test;
import pl.hellopoland.bo.*;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.service.SightEventService;
import java.lang.reflect.Proxy;
import java.util.*;
import static org.junit.Assert.*;

public class ExternalOfferCatalogTest {
  private final ExternalOfferCatalog catalog = new ExternalOfferCatalog();
  private final Sight sight = new Sight();
  private final Map<Long, SightEvent> offers = new HashMap<>();
  private final Map<String, Long> links = new HashMap<>();
  private boolean incompatibleOptions;
  private int creates;
  private Long legacyId;

  @Before public void setup() {
    sight.setId(10L); sight.setActive(true); sight.setPartner(new Partner());
    catalog.em = (EntityManager) Proxy.newProxyInstance(getClass().getClassLoader(),
        new Class<?>[]{EntityManager.class}, (proxy, method, args) -> switch (method.getName()) {
          case "find" -> args[0] == Sight.class ? sight : offers.get(args[1]);
          case "createNativeQuery" -> query((String) args[0]);
          default -> throw new AssertionError(method);
        });
    catalog.conflicts = new ExternalCatalogConflicts() {
      @Override public Review offers(long id, String name, ExternalTicketSelection source, String search) {
        return new Review(List.of(), "reviewed", null, false);
      }
    };
    catalog.offers = new SightEventService() {
      @Override public SightEvent createExternalDraft(Sight parent, String name, String provider, String description) {
        creates++;
        var offer = offer(100L + creates, provider);
        offer.setName(name); offer.setDescription(description);
        return offer;
      }
    };
  }

  @Test public void emptyDraftHasStableIdentityAndRetryPreservesHpContentAndPublication() {
    var source = source("BILEDO", "event");
    var first = catalog.ensure(10, null, "Wystawa", source, "Opis", "reviewed");
    offers.get(first.offerId()).setPublished(true);
    var repeated = catalog.ensure(10, null, "Zmieniona nazwa Biledo", source, "Inny opis", null);
    assertTrue(first.createdOffer()); assertFalse(repeated.createdOffer());
    assertEquals(first.offerId(), repeated.offerId()); assertEquals(1, creates);
    assertEquals("Opis", offers.get(first.offerId()).getDescription());
    assertEquals("Wystawa", offers.get(first.offerId()).getName());
    assertTrue(offers.get(first.offerId()).isPublished());
  }

  @Test public void explicitExistingOfferCanBeLinkedButCannotBeReusedForAnotherEvent() {
    offer(77, "NEXT_PROVIDER");
    var source = source("NEXT_PROVIDER", "event");
    assertEquals(77, catalog.ensure(10, 77L, "Wystawa", source, null, null).offerId());
    rejected(() -> catalog.ensure(10, 77L, "Wystawa", source("NEXT_PROVIDER", "other"), null, null));
    assertEquals(0, creates);
  }

  @Test public void rejectsStaleReviewWrongSupplierWrongParentAndIncompatibleLegacyOptions() {
    rejected(() -> catalog.ensure(10, null, "Wystawa", source("BILEDO", "event"), null, "stale"));
    offer(70, "HELLOTICKET");
    rejected(() -> catalog.ensure(10, 70L, "Wystawa", source("BILEDO", "event"), null, null));
    var external = offer(71, "BILEDO");
    external.setSight(new Sight());
    rejected(() -> catalog.ensure(10, 71L, "Wystawa", source("BILEDO", "event"), null, null));
    offer(72, "BILEDO"); incompatibleOptions = true;
    rejected(() -> catalog.ensure(10, 72L, "Wystawa", source("BILEDO", "event"), null, null));
    assertEquals(0, creates); assertTrue(links.isEmpty());
  }

  @Test public void boundOfferCannotBeReplacedAndHtCannotUseTheExternalCatalog() {
    var first = catalog.ensure(10, null, "Wystawa", source("BILEDO", "event"), null, "reviewed");
    offer(73, "BILEDO");
    rejected(() -> catalog.ensure(10, 73L, "Wystawa", source("BILEDO", "event"), null, null));
    rejected(() -> catalog.ensure(10, null, "Wystawa", source("HELLOTICKET", "event"), null, "reviewed"));
    assertEquals(first.offerId(), catalog.ensure(10, null, "Wystawa", source("BILEDO", "event"), null, null).offerId());
  }

  @Test public void legacyVariantBindingIsAdoptedWithoutCreatingAnotherOffer() {
    offer(88, "BILEDO"); legacyId = 88L;
    var result = catalog.ensure(10, null, "Wystawa", source("BILEDO", "event"), null, null);
    assertEquals(88, result.offerId()); assertFalse(result.createdOffer());
    assertEquals(0, creates); assertEquals(1, links.size());
    legacyId = 89L;
    rejected(() -> catalog.ensure(10, null, "Wystawa", source("BILEDO", "event"), null, null));
  }

  private SightEvent offer(long id, String provider) {
    var offer = new SightEvent(); offer.setId(id); offer.setSight(sight);
    offer.setActive(true); offer.setTicketProviderCode(provider); offers.put(id, offer); return offer;
  }
  private ExternalTicketSelection source(String provider, String event) {
    return new ExternalTicketSelection(provider, "sandbox", "partner", event, "venue", null, null, null, null);
  }
  private static void rejected(Runnable action) {
    try { action.run(); fail("Expected a conflict"); } catch (ConflictingException expected) { /* unchanged */ }
  }
  private Object query(String sql) {
    var parameters = new HashMap<String, Object>();
    return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Query.class}, (proxy, method, args) -> {
      if (method.getName().equals("setParameter")) { parameters.put((String) args[0], args[1]); return proxy; }
      String key = parameters.get("provider") + "/" + parameters.get("env") + "/" + parameters.get("partner")
          + "/" + parameters.get("event") + "/" + parameters.get("venue");
      if (sql.startsWith("select 1 from pg_advisory")) return 1;
      if (sql.startsWith("insert")) { links.put(key, (Long) parameters.get("id")); return 1; }
      if (sql.contains("external_ticket_option")) {
        if (parameters.containsKey("id")) return incompatibleOptions ? List.of(1L) : List.of();
        return legacyId == null ? List.of() : List.of(legacyId);
      }
      if (parameters.containsKey("id")) return links.entrySet().stream().filter(entry -> !entry.getKey().equals(key)
          && entry.getValue().equals(parameters.get("id"))).map(Map.Entry::getValue).toList();
      return links.containsKey(key) ? List.of(links.get(key)) : List.of();
    });
  }
}
