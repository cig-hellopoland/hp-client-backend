package pl.hellopoland.biledo;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import pl.hellopoland.externaltickets.ExternalTicketAdapter;
import pl.hellopoland.externaltickets.ExternalTicketSelection;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class BiledoTicketAdapter implements ExternalTicketAdapter {
  @Inject
  BiledoCatalogClient client;

  @Override
  public String providerCode() {
    return "BILEDO";
  }

  @Override
  public boolean canRead(String environment) {
    return client.configuredFor(environment);
  }

  @Override
  public boolean canSell(String environment) {
    return "sandbox".equals(environment) && canRead(environment)
        && "true".equalsIgnoreCase(System.getenv("BILEDO_ENABLE_SANDBOX_CHECKOUT"));
  }

  @Override
  public boolean isAvailable(ExternalTicketSelection selection) {
    return validatedCost(selection, null).isPresent();
  }

  @Override
  public Optional<BigDecimal> quote(ExternalTicketSelection selection, int quantity) {
    return validatedCost(selection, quantity);
  }

  private Optional<BigDecimal> validatedCost(ExternalTicketSelection selection, Integer quantity) {
    JsonObject term = object(client.read("/term/" + uuid(selection.termRef())));
    Instant now = Instant.now();
    Instant entry = instant(term, "start");
    Instant from = instant(term, "available_from");
    Instant to = instant(term, "available_to");
    if (!bool(term, "available") || term.getInt("status", 1) != 1
        || !matches(term, "event_uuid", selection.eventRef())
        || !matches(term, "partner_uuid", selection.partnerRef())
        || (selection.venueRef() != null && !matches(term, "venue_uuid", selection.venueRef()))
        || entry == null || !entry.equals(selection.entryAt()) || !entry.isAfter(now)
        || (from != null && from.isAfter(now)) || (to != null && !to.isAfter(now))) {
      return Optional.empty();
    }
    JsonObject event = object(client.read("/event/" + uuid(selection.eventRef())));
    if (JsonValue.FALSE.equals(event.get("available"))
        || (event.get("required_regulations_uuids") instanceof JsonArray rules && !rules.isEmpty())) {
      return Optional.empty();
    }

    String setupId = uuid(term.getString("placesetup_uuid"));
    JsonObject setup = object(client.read("/placesetup/" + setupId));
    // The pilot sells unnumbered places without a capacity limit.
    if (!bool(setup, "no_place_limit") || setup.getInt("seatplans_count", -1) != 0) {
      return Optional.empty();
    }
    JsonObject place = find(client.read("/placesetup/" + setupId + "/place?limit=100"),
        selection.placeRef());
    if (place == null || place.getInt("type", 0) != 2
        || JsonValue.FALSE.equals(place.get("available"))) {
      return Optional.empty();
    }
    JsonObject variant = find(client.read("/pricelist/" + uuid(term.getString("pricelist_uuid"))
        + "/item"), selection.variantRef());
    if (variant == null || !quantityAllowed(variant, quantity)
        || !(variant.get("place_groups") instanceof JsonArray groups)
        || groups.getValuesAs(JsonString.class).stream()
            .noneMatch(group -> group.getString().equals(place.getString("placegroup_uuid", "")))) {
      return Optional.empty();
    }
    BigDecimal cost = variant.getJsonNumber("price").bigDecimalValue();
    return cost.signum() > 0 ? Optional.of(cost) : Optional.empty();
  }

  private boolean quantityAllowed(JsonObject variant, Integer quantity) {
    int minimum = positiveLimit(variant, "minimum_quantity", 1);
    int maximum = positiveLimit(variant, "maximum_quantity", Integer.MAX_VALUE);
    return minimum <= maximum && (quantity == null || (quantity >= minimum && quantity <= maximum));
  }

  @Override
  public String reserve(ExternalTicketSelection selection, int quantity, BigDecimal total) {
    var line = Json.createObjectBuilder().add("place_uuid", selection.placeRef())
        .add("pricelistitem_uuid", selection.variantRef()).add("quantity", quantity);
    var group = Json.createObjectBuilder().add("partner_uuid", selection.partnerRef())
        .add("term_uuid", selection.termRef()).add("places", Json.createArrayBuilder().add(line));
    var body = Json.createObjectBuilder().add("validation_amount", total)
        .add("validation_ticket_number", quantity).add("places", Json.createArrayBuilder().add(group));
    return uuid(object(client.write("PUT", "/order", body.build())).getString("uuid"));
  }

  @Override
  public Reservation inspect(String providerOrderRef) {
    JsonObject order = object(client.read("/order/" + uuid(providerOrderRef)));
    State state = switch (order.getInt("status", 0)) {
      case 1, 2 -> State.WAITING;
      case 100 -> State.ACCEPTED;
      case 101, 102 -> State.SETTLING;
      case 200, 300 -> State.PAID;
      case 3, 103, 104 -> State.REJECTED;
      default -> State.UNKNOWN;
    };
    var amount = order.getJsonNumber("amount");
    return new Reservation(state, instant(order, "duedate"), amount == null ? null : amount.bigDecimalValue());
  }

  @Override
  public void settle(String providerOrderRef) {
    client.write("POST", "/order/" + uuid(providerOrderRef) + "/payoff", null);
  }

  @Override
  public List<IssuedTicket> fetchTickets(String providerOrderRef, ExternalTicketSelection selection) {
    return array(client.read("/order/" + uuid(providerOrderRef) + "/tickets"))
        .getValuesAs(JsonObject.class).stream()
        .map(ticket -> {
          var term = ticket.getJsonObject("term");
          var variant = ticket.getJsonObject("pricelistitem");
          var place = ticket.getJsonObject("place");
          String code = ticket.getString("code");
          if (!matches(ticket, "status", "sold") || !matches(term, "uuid", selection.termRef())
              || expectedButDifferent(variant, selection.variantRef())
              || expectedButDifferent(place, selection.placeRef())
              || !code.matches("[0-9]{16}|[0-9]{20}")) {
            throw new IllegalArgumentException("Biledo returned a ticket inconsistent with the reservation");
          }
          return new IssuedTicket(uuid(ticket.getString("uuid")), code);
        }).toList();
  }

  private boolean expectedButDifferent(JsonObject object, String reference) {
    return object != null && object.containsKey("uuid") && !matches(object, "uuid", reference);
  }

  private String uuid(String value) {
    return UUID.fromString(value).toString();
  }

  private boolean matches(JsonObject json, String name, String value) {
    return json != null && json.get(name) instanceof JsonString item && value.equals(item.getString());
  }

  private boolean bool(JsonObject json, String name) {
    return JsonValue.TRUE.equals(json.get(name));
  }

  private Instant instant(JsonObject json, String name) {
    return json.get(name) instanceof JsonString item
        ? OffsetDateTime.parse(item.getString()).toInstant() : null;
  }

  private int positiveLimit(JsonObject json, String name, int fallback) {
    int value = json.getInt(name, fallback);
    return value > 0 ? value : fallback;
  }

  private JsonObject find(JsonValue data, String ref) {
    return array(data).getValuesAs(JsonObject.class).stream()
        .filter(item -> matches(item, "uuid", ref)).findFirst().orElse(null);
  }

  private JsonArray array(JsonValue value) {
    return value.asJsonArray();
  }

  private JsonObject object(JsonValue value) {
    return value.asJsonObject();
  }
}
