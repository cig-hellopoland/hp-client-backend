package pl.hellopoland.externaltickets;

import jakarta.json.*;
import jakarta.persistence.*;
import org.junit.Test;
import java.lang.reflect.Proxy;
import java.util.*;
import static org.junit.Assert.*;

public class ExternalCatalogStatusTest {
  @Test public void readsOneBatchForThePageAndPreservesPaginationAndSourceContent() {
    var fixture = new Fixture();
    fixture.rows = List.<Object[]>of(new Object[]{"first", 22L, "Nazwa HP", "", true});
    var page = Json.createObjectBuilder().add("items", Json.createArrayBuilder()
        .add(Json.createObjectBuilder().add("uuid", "first").add("name", "Nazwa Biledo"))
        .add(Json.createObjectBuilder().add("uuid", "second").add("desc", "Opis")))
        .add("page", 2).add("total", 30).add("hasMore", false).build();
    var result = fixture.service.annotate(page, "partners", "NEXT_PROVIDER", "sandbox", null);
    assertEquals(1, fixture.queries);
    assertEquals("NEXT_PROVIDER", fixture.parameters.get("provider"));
    assertEquals("sandbox", fixture.parameters.get("env"));
    assertEquals(List.of("first", "second"), fixture.parameters.get("refs"));
    assertFalse(fixture.parameters.containsKey("partner"));
    assertEquals(2, result.getInt("page")); assertEquals(30, result.getInt("total"));
    var first = result.getJsonArray("items").getJsonObject(0);
    assertEquals("Nazwa Biledo", first.getString("name"));
    assertEquals(22, first.getJsonArray("hpLinks").getJsonObject(0).getInt("id"));
    var second = result.getJsonArray("items").getJsonObject(1);
    assertEquals("Opis", second.getString("desc")); assertTrue(second.getJsonArray("hpLinks").isEmpty());
  }

  @Test public void flagsUnusableTargetsAndAmbiguousBindingsPerVenueWithoutHidingThem() {
    var fixture = new Fixture();
    fixture.rows = List.of(new Object[]{"event", 3L, "Zablokowana", "venue-a", false},
        new Object[]{"event", 4L, "Pierwsza", "venue-b", true},
        new Object[]{"event", 5L, "Druga", "venue-b", true},
        new Object[]{"event", 6L, "Prawidłowa", "venue-c", true});
    var page = Json.createObjectBuilder().add("items", Json.createArrayBuilder()
        .add(Json.createObjectBuilder().add("uuid", "event"))).build();
    var links = fixture.service.annotate(page, "offers", "BILEDO", "production", "partner")
        .getJsonArray("items").getJsonObject(0).getJsonArray("hpLinks");
    assertEquals(4, links.size());
    assertTrue(links.getJsonObject(0).getBoolean("requiresReview"));
    assertTrue(links.getJsonObject(1).getBoolean("requiresReview"));
    assertTrue(links.getJsonObject(2).getBoolean("requiresReview"));
    assertFalse(links.getJsonObject(3).getBoolean("requiresReview"));
    assertEquals("partner", fixture.parameters.get("partner"));
    assertEquals("production", fixture.parameters.get("env"));
  }

  @Test public void emptyPageDoesNotReadTheDatabase() {
    var fixture = new Fixture();
    var page = Json.createObjectBuilder().add("items", Json.createArrayBuilder()).add("hasMore", false).build();
    assertEquals(page, fixture.service.annotate(page, "venues", "BILEDO", "sandbox", "p"));
    assertEquals(0, fixture.queries);
  }

  private static class Fixture {
    final ExternalCatalogStatus service = new ExternalCatalogStatus();
    final Map<String, Object> parameters = new HashMap<>();
    List<Object[]> rows = List.of();
    int queries;
    Fixture() {
      service.em = (EntityManager) Proxy.newProxyInstance(getClass().getClassLoader(),
          new Class<?>[]{EntityManager.class}, (proxy, method, args) -> {
            if (!method.getName().equals("createNativeQuery")) throw new AssertionError(method);
            queries++;
            return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Query.class},
                (query, operation, values) -> {
                  if (operation.getName().equals("setParameter")) {
                    parameters.put((String) values[0], values[1]); return query;
                  }
                  if (operation.getName().equals("getResultList")) return rows;
                  throw new AssertionError(operation);
                });
          });
    }
  }
}
