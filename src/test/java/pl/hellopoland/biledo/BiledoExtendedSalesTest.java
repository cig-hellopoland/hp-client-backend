package pl.hellopoland.biledo;

import jakarta.json.*;
import org.junit.Test;
import pl.hellopoland.externaltickets.*;
import java.io.StringReader;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import static org.junit.Assert.*;

public class BiledoExtendedSalesTest {
  static final String PARTNER = "00000000-0000-0000-0000-000000000001";
  static final String EVENT = "00000000-0000-0000-0000-000000000002";
  static final String TERM = "00000000-0000-0000-0000-000000000003";
  static final String VARIANT = "00000000-0000-0000-0000-000000000004";
  static final String SETUP = "00000000-0000-0000-0000-000000000005";
  static final String GROUP = "00000000-0000-0000-0000-000000000006";
  static final String RULE = "00000000-0000-0000-0000-000000000007";
  static final String FIRST = "00000000-0000-0000-0000-000000000008";
  static final String SECOND = "00000000-0000-0000-0000-000000000009";

  @Test
  public void reservesSelectedNumberedSeatsWithVerifiedRulesAndOriginalCart() {
    var fixture = new Fixture(true);
    var draft = fixture.options.draft(id(PARTNER), id(EVENT), id(TERM), id(VARIANT), id(GROUP), null);
    assertTrue(draft.selection().numbered());
    var details = fixture.adapter.purchaseDetails(draft.selection());
    var rule = details.regulations().getFirst();
    var purchase = new ExternalPurchaseData(List.of(FIRST, SECOND), Map.of(RULE, rule.version()),
        Map.of(FIRST, "Rząd 1, miejsce 1", SECOND, "Rząd 1, miejsce 2"));
    UUID cart = UUID.randomUUID();
    assertEquals(new BigDecimal("10.00"), fixture.adapter.quote(draft.selection(), 2, purchase).orElseThrow());
    fixture.adapter.reserve(draft.selection(), 2, new BigDecimal("20.00"), purchase, cart);
    assertEquals(List.of("/cart/numbered", "/order"), fixture.client.writes);
    var payload = fixture.client.payloads.getLast();
    assertEquals(cart.toString(), payload.getString("cart_uuid"));
    assertEquals(2, payload.getJsonArray("places").getJsonObject(0).getJsonArray("places").size());
    assertEquals(RULE, payload.getJsonArray("accepted_regulations_uuids").getString(0));
    var tickets = fixture.adapter.fetchTickets(PARTNER, draft.selection(), purchase);
    assertEquals(2, tickets.size());
    assertEquals("Rząd 1, miejsce 1", tickets.getFirst().seatLabel());
    assertEquals("0000123456789012", tickets.getFirst().accessCode());
  }

  @Test
  public void operatorImportsTheLiveTermGroupInsteadOfTheStaticPlaceGroup() {
    var fixture = new Fixture(true);
    var original = (JsonArray) fixture.client.data.get("/placesetup/" + SETUP + "/place");
    var altered = Json.createArrayBuilder();
    original.getValuesAs(JsonObject.class).forEach(place -> altered.add(Json.createObjectBuilder(place)
        .add("placegroup_uuid", PARTNER)));
    fixture.client.data.put("/placesetup/" + SETUP + "/place", altered.build());
    var draft = fixture.options.draft(id(PARTNER), id(EVENT), id(TERM), id(VARIANT), id(GROUP), null);
    assertEquals(GROUP, draft.selection().placeGroupRef());
    var catalog = fixture.client.prices(id(TERM));
    assertEquals(GROUP, catalog.getJsonArray("items").getJsonObject(0).getJsonArray("choices")
        .getJsonObject(0).getString("group"));
    assertTrue(fixture.client.writes.isEmpty());
  }

  @Test
  public void changedRegulationsAndLiveSeatGroupsStopAnOrderBeforeWrites() {
    var fixture = new Fixture(true);
    var selection = fixture.selection();
    var rule = fixture.adapter.purchaseDetails(selection).regulations().getFirst();
    var purchase = new ExternalPurchaseData(List.of(FIRST), Map.of(RULE, rule.version()));
    fixture.client.data.put("/regulations/" + RULE, object("{\"uuid\":\"" + RULE + "\",\"partner_uuid\":\""
        + PARTNER + "\",\"active\":true,\"title\":\"Nowy regulamin\",\"content\":\"Zmiana\"}"));
    assertTrue(fixture.adapter.quote(selection, 1, purchase).isEmpty());
    fixture = new Fixture(true);
    selection = fixture.selection();
    rule = fixture.adapter.purchaseDetails(selection).regulations().getFirst();
    purchase = new ExternalPurchaseData(List.of(FIRST), Map.of(RULE, rule.version()));
    fixture.client.data.put("/term/" + TERM + "/place", array("[{\"place_uuid\":\"" + FIRST
        + "\",\"placegroup_uuid\":\"other\",\"available_places\":1}]"));
    assertTrue(fixture.adapter.quote(selection, 1, purchase).isEmpty());
    assertTrue(fixture.client.writes.isEmpty());
  }

  @Test
  public void limitedUnnumberedPoolUsesHoldAndNeverFallsBackWhenAvailabilityFails() {
    var fixture = new Fixture(false);
    var selection = fixture.selection();
    var rule = fixture.adapter.purchaseDetails(selection).regulations().getFirst();
    var purchase = new ExternalPurchaseData(List.of(), Map.of(RULE, rule.version()));
    assertTrue(fixture.adapter.quote(selection, 3, purchase).isEmpty());
    fixture.adapter.reserve(selection, 2, new BigDecimal("20.00"), purchase, UUID.randomUUID());
    assertEquals("/cart/unnumbered", fixture.client.writes.getFirst());
    fixture.client.data.remove("/term/" + TERM + "/place");
    try {
      fixture.adapter.quote(selection, 1, purchase);
      fail("Unavailable upstream response must block a limited sale");
    } catch (IllegalStateException expected) {
      assertEquals(2, fixture.client.writes.size());
    }
  }

  @Test
  public void failedHoldIsReleasedBeforeAnyOrderAndWrongSeatsAreRejected() {
    var fixture = new Fixture(true);
    var selection = fixture.selection();
    var rule = fixture.adapter.purchaseDetails(selection).regulations().getFirst();
    var purchase = new ExternalPurchaseData(List.of(FIRST), Map.of(RULE, rule.version()));
    fixture.client.failHold = true;
    try {
      fixture.adapter.reserve(selection, 1, new BigDecimal("10.00"), purchase, UUID.randomUUID());
      fail("Hold failure must stop reservation");
    } catch (IllegalStateException expected) {
      assertEquals(2, fixture.client.writes.size());
      assertTrue(fixture.client.writes.getLast().contains("/cancel?"));
      assertFalse(fixture.client.writes.contains("/order"));
    }
    try {
      fixture.adapter.fetchTickets(PARTNER, selection, purchase);
      fail("A ticket for an unselected seat must be rejected");
    } catch (IllegalArgumentException expected) {
      assertNotNull(expected.getMessage());
    }
  }

  private static class Fixture {
    final Client client = new Client();
    final BiledoPurchaseOptions options = new BiledoPurchaseOptions();
    final BiledoTicketAdapter adapter = new BiledoTicketAdapter();
    final boolean numbered;

    Fixture(boolean numbered) {
      this.numbered = numbered;
      options.client = client;
      adapter.client = client;
      adapter.options = options;
      client.data.put("/term/" + TERM, object("{\"uuid\":\"" + TERM + "\",\"partner_uuid\":\"" + PARTNER
          + "\",\"event_uuid\":\"" + EVENT + "\",\"placesetup_uuid\":\"" + SETUP
          + "\",\"pricelist_uuid\":\"" + VARIANT + "\",\"start\":\"" + Instant.now().plusSeconds(3600)
          + "\",\"available\":true,\"status\":1}"));
      client.data.put("/placesetup/" + SETUP, object("{\"no_place_limit\":false,\"seatplans_count\":0}"));
      client.data.put("/placesetup/" + SETUP + "/sector", array("[]"));
      client.data.put("/placesetup/" + SETUP + "/group", array("[{\"uuid\":\"" + GROUP + "\",\"name\":\"Sala\"}]"));
      client.data.put("/pricelist/" + VARIANT + "/item", array("[{\"uuid\":\"" + VARIANT
          + "\",\"name\":\"Normalny\",\"price\":10.00,\"place_groups\":[\"" + GROUP + "\"]}]"));
      client.data.put("/event/" + EVENT, object("{\"available\":true,\"required_regulations_uuids\":[\"" + RULE + "\"]}"));
      client.data.put("/regulations/" + RULE, object("{\"uuid\":\"" + RULE + "\",\"partner_uuid\":\"" + PARTNER
          + "\",\"active\":true,\"title\":\"Regulamin\",\"content\":\"Warunki\"}"));
      String place = "{\"uuid\":\"%s\",\"placegroup_uuid\":\"" + GROUP
          + "\",\"type\":" + (numbered ? 1 : 2) + ",\"row\":\"1\",\"seat\":\"1\"}";
      client.data.put("/placesetup/" + SETUP + "/place", array("[" + place.formatted(FIRST)
          + (numbered ? "," + place.formatted(SECOND) : "") + "]"));
      client.data.put("/term/" + TERM + "/place", array("[{\"place_uuid\":\"" + FIRST + "\",\"placegroup_uuid\":\""
          + GROUP + "\",\"available_places\":2},{\"place_uuid\":\"" + SECOND + "\",\"placegroup_uuid\":\""
          + GROUP + "\",\"available_places\":1}]"));
      String ticket = "{\"uuid\":\"%s\",\"status\":\"sold\",\"code\":\"0000123456789012\",\"term\":{\"uuid\":\""
          + TERM + "\"},\"place\":{\"uuid\":\"%s\"}}";
      client.data.put("/order/" + PARTNER + "/tickets", array("[" + ticket.formatted(EVENT, FIRST) + ","
          + ticket.formatted(TERM, SECOND).replace("0000123456789012", "0000123456789013") + "]"));
    }

    ExternalTicketSelection selection() {
      return new ExternalTicketSelection("BILEDO", "sandbox", PARTNER, EVENT, null, TERM, FIRST, VARIANT,
          Instant.parse(((JsonObject) client.data.get("/term/" + TERM)).getString("start")))
          .withPlaces(numbered, true, GROUP);
    }
  }

  private static class Client extends BiledoCatalogClient {
    final Map<String, JsonValue> data = new HashMap<>();
    final List<String> writes = new ArrayList<>();
    final List<JsonObject> payloads = new ArrayList<>();
    boolean failHold;
    @Override public String environment() { return "sandbox"; }
    @Override JsonValue read(String path) {
      if (path.startsWith("/cart/")) return Json.createObjectBuilder().add("cart_uuid", path.split("/")[2]).build();
      if (!data.containsKey(path)) throw new IllegalStateException("Unavailable fixture endpoint");
      return data.get(path);
    }
    @Override JsonArray readAll(String path) { return (JsonArray) read(path); }
    @Override JsonValue write(String method, String path, JsonObject body) {
      writes.add(path);
      if (body != null) payloads.add(body);
      if (path.startsWith("/cart/")) {
        if (failHold && method.equals("POST")) throw new IllegalStateException("Hold failed");
        return Json.createObjectBuilder().add("cart_uuid", body == null ? PARTNER : body.getString("cart_uuid"))
            .add("lifetime", Instant.now().plusSeconds(600).toString()).build();
      }
      return object("{\"uuid\":\"" + PARTNER + "\"}");
    }
  }

  private static UUID id(String value) { return UUID.fromString(value); }
  private static JsonObject object(String value) { return Json.createReader(new StringReader(value)).readObject(); }
  private static JsonArray array(String value) { return Json.createReader(new StringReader(value)).readArray(); }
}
