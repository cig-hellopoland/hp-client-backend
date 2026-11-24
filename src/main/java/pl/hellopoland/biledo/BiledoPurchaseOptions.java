package pl.hellopoland.biledo;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.json.*;
import pl.hellopoland.externaltickets.ExternalTicketAdapter.*;
import pl.hellopoland.externaltickets.ExternalTicketSelection;
import pl.hellopoland.externaltickets.ExternalPurchaseData;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;

@ApplicationScoped
public class BiledoPurchaseOptions {
  @Inject BiledoCatalogClient client;

  public record Source(JsonObject term, JsonObject variant, JsonObject setup, List<JsonObject> places) {}

  public Source source(String termRef, String variantRef) {
    var term = object(client.read("/term/" + uuid(termRef)));
    var variant = ((JsonArray) client.read("/pricelist/" + uuid(term.getString("pricelist_uuid")) + "/item"))
        .getValuesAs(JsonObject.class).stream().filter(item -> variantRef.equals(item.getString("uuid")))
        .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown price variant"));
    String setupRef = uuid(term.getString("placesetup_uuid"));
    var setup = object(client.read("/placesetup/" + setupRef));
    var places = client.readAll("/placesetup/" + setupRef + "/place").getValuesAs(JsonObject.class).stream()
        .filter(place -> !JsonValue.FALSE.equals(place.get("available"))).toList();
    return new Source(term, variant, setup, places);
  }

  public BiledoTicketAdapter.DraftVariant draft(UUID partner, UUID event, UUID term, UUID variant, UUID group, UUID place) {
    var source = source(term.toString(), variant.toString());
    if (!partner.toString().equals(source.term.getString("partner_uuid"))
        || !event.toString().equals(source.term.getString("event_uuid"))) {
      throw new IllegalArgumentException("Term does not belong to event");
    }
    var allowedGroups = source.variant.getJsonArray("place_groups").getValuesAs(JsonString.class).stream()
        .map(JsonString::getString).toList();
    var places = client.termPlaces(term.toString(), source.setup, source.places).stream()
        .filter(item -> allowedGroups.contains(item.getString("placegroup_uuid")))
        .filter(item -> group == null || group.toString().equals(item.getString("placegroup_uuid")))
        .filter(item -> place == null || place.toString().equals(item.getString("uuid"))).toList();
    if (places.isEmpty()) throw new IllegalArgumentException("No matching places");
    var first = places.getFirst();
    boolean numbered = first.getInt("type") == 1;
    String groupRef = first.getString("placegroup_uuid");
    if (places.stream().anyMatch(item -> item.getInt("type") != first.getInt("type")
        || !groupRef.equals(item.getString("placegroup_uuid"))) || (!numbered && places.size() != 1)) {
      throw new IllegalArgumentException("Choose a single place or numbered group");
    }
    var selection = new ExternalTicketSelection("BILEDO", client.environment(), partner.toString(), event.toString(),
        text(source.term, "venue_uuid"), term.toString(), first.getString("uuid"), variant.toString(), date(source.term, "start"))
        .withPlaces(numbered, numbered || !source.setup.getBoolean("no_place_limit", false), groupRef);
    // Validate the supplier regulations before an operator saves the draft.
    regulations(selection);
    return new BiledoTicketAdapter.DraftVariant(selection, source.variant.getString("name", "Bilet"));
  }

  public PurchaseDetails details(ExternalTicketSelection selection) {
    var source = source(selection.termRef(), selection.variantRef());
    validateTerm(selection, source.term);
    validateCapacity(selection, source.setup);
    var places = availablePlaces(selection, source);
    int minimum = limit(source.variant, "minimum_quantity", 1);
    int maximum = Math.min(20, limit(source.variant, "maximum_quantity", 20));
    if (selection.numbered()) maximum = Math.min(maximum, places.size());
    else if (selection.capacityLimited()) {
      maximum = Math.min(maximum, places.isEmpty() ? 0 : places.getFirst().getInt("available_places", 0));
    }
    if (places.isEmpty()) maximum = 0;
    var sectors = new HashMap<String, String>();
    if (selection.numbered()) {
      ((JsonArray) client.read("/placesetup/" + uuid(source.term.getString("placesetup_uuid")) + "/sector"))
          .getValuesAs(JsonObject.class).forEach(sector -> sectors.put(sector.getString("uuid"), sector.getString("name")));
    }
    var seats = selection.numbered() ? places.stream().map(item -> new Seat(item.getString("uuid"),
        "Rząd " + Objects.toString(text(item, "row"), "—") + ", miejsce " + Objects.toString(text(item, "seat"), "—")
            + (text(item, "sector_uuid") == null ? "" : " · sektor "
                + sectors.getOrDefault(text(item, "sector_uuid"), text(item, "sector_uuid")))))
        .toList() : List.<Seat>of();
    return new PurchaseDetails(minimum, maximum, seats, regulations(selection));
  }

  public Optional<BigDecimal> quote(ExternalTicketSelection selection, int quantity, ExternalPurchaseData purchase) {
    var source = source(selection.termRef(), selection.variantRef());
    validateTerm(selection, source.term);
    validateCapacity(selection, source.setup);
    var places = availablePlaces(selection, source);
    int minimum = limit(source.variant, "minimum_quantity", 1);
    int maximum = Math.min(20, limit(source.variant, "maximum_quantity", 20));
    if (quantity < minimum || quantity > maximum) return Optional.empty();
    if (selection.numbered()) {
      var available = places.stream().map(item -> item.getString("uuid")).toList();
      if (purchase.places().size() != quantity || !available.containsAll(purchase.places())) return Optional.empty();
    } else if (!purchase.places().isEmpty() || places.isEmpty()
        || (selection.capacityLimited() && places.getFirst().getInt("available_places", 0) < quantity)) return Optional.empty();
    var expected = new TreeMap<String, String>();
    regulations(selection).forEach(rule -> expected.put(rule.reference(), rule.version()));
    if (!expected.equals(purchase.acceptedRegulations())) return Optional.empty();
    var amount = source.variant.getJsonNumber("price").bigDecimalValue();
    return amount.signum() > 0 ? Optional.of(amount) : Optional.empty();
  }

  private List<JsonObject> availablePlaces(ExternalTicketSelection selection, Source source) {
    Map<String, JsonObject> availability = new HashMap<>();
    if (selection.capacityLimited() || selection.numbered()) {
      var response = client.read("/term/" + uuid(selection.termRef()) + "/place");
      ((JsonArray) response).getValuesAs(JsonObject.class).forEach(place -> availability.put(place.getString("place_uuid"), place));
    }
    var result = new ArrayList<JsonObject>();
    var groups = source.variant.getJsonArray("place_groups").getValuesAs(JsonString.class).stream()
        .map(JsonString::getString).toList();
    for (var place : source.places) {
      if ((place.getInt("type") == 1) != selection.numbered()) continue;
      var current = availability.get(place.getString("uuid"));
      String group = current == null ? place.getString("placegroup_uuid") : current.getString("placegroup_uuid");
      if (!groups.contains(group) || (selection.placeGroupRef() != null && !selection.placeGroupRef().equals(group))) continue;
      if (!selection.numbered() && !selection.placeRef().equals(place.getString("uuid"))) continue;
      if ((selection.capacityLimited() || selection.numbered())
          && (current == null || current.getInt("available_places", 0) <= 0)) continue;
      var merged = Json.createObjectBuilder(place);
      if (current != null) merged.add("available_places", current.getInt("available_places"));
      result.add(merged.build());
    }
    return result;
  }

  public List<Regulation> regulations(ExternalTicketSelection selection) {
    var event = object(client.read("/event/" + uuid(selection.eventRef())));
    if (JsonValue.FALSE.equals(event.get("available"))) throw new IllegalArgumentException("Event unavailable");
    if (!(event.get("required_regulations_uuids") instanceof JsonArray required)) return List.of();
    var result = new ArrayList<Regulation>();
    for (var ref : required.getValuesAs(JsonString.class)) {
      var rule = object(client.read("/regulations/" + uuid(ref.getString())));
      if (!rule.getBoolean("active", false) || !selection.partnerRef().equals(rule.getString("partner_uuid"))) {
        throw new IllegalArgumentException("Regulation unavailable");
      }
      String url = text(rule, "pdf_url_pl");
      if (url != null && !url.startsWith("https://")) url = null;
      String title = Objects.toString(text(rule, "title"), "Regulamin");
      String content = Objects.toString(text(rule, "content"), "");
      if (content.isBlank() && url == null) throw new IllegalArgumentException("Missing regulation content");
      result.add(new Regulation(ref.getString(), version(rule), title, content, url));
    }
    return result;
  }

  private String version(JsonObject rule) {
    try {
      var fields = new TreeMap<String, String>();
      rule.forEach((key, value) -> fields.put(key, value.toString()));
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(fields.toString().getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
  }

  private void validateTerm(ExternalTicketSelection selection, JsonObject term) {
    Instant now = Instant.now();
    Instant from = date(term, "available_from"), until = date(term, "available_to");
    if (!selection.partnerRef().equals(term.getString("partner_uuid"))
        || !selection.eventRef().equals(term.getString("event_uuid"))
        || !Objects.equals(selection.venueRef(), text(term, "venue_uuid"))
        || !selection.entryAt().equals(date(term, "start")) || !selection.entryAt().isAfter(now)
        || !term.getBoolean("available", false) || term.getInt("status", 1) != 1
        || (from != null && from.isAfter(now)) || (until != null && !until.isAfter(now))) {
      throw new IllegalArgumentException("Term unavailable or changed");
    }
  }

  private void validateCapacity(ExternalTicketSelection selection, JsonObject setup) {
    if (selection.capacityLimited() != (selection.numbered() || !setup.getBoolean("no_place_limit", false))) {
      throw new IllegalArgumentException("Place capacity rules changed; operator must review the variant");
    }
  }

  static JsonObject object(JsonValue value) { return (JsonObject) value; }
  static String uuid(String value) { return UUID.fromString(value).toString(); }
  static String text(JsonObject object, String key) { return object.get(key) instanceof JsonString value ? value.getString() : null; }
  static Instant date(JsonObject object, String key) {
    String value = text(object, key);
    return value == null ? null : OffsetDateTime.parse(value).toInstant();
  }
  private int limit(JsonObject object, String field, int fallback) {
    return object.get(field) instanceof JsonNumber value && value.intValue() > 0 ? value.intValue() : fallback;
  }
}
