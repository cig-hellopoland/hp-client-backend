package pl.hellopoland.biledo;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.json.*;
import pl.hellopoland.externaltickets.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

@ApplicationScoped
public class BiledoTicketAdapter implements ExternalTicketAdapter {
  @Inject BiledoCatalogClient client;
  @Inject BiledoPurchaseOptions options;

  @Override public String providerCode() { return "BILEDO"; }
  @Override public boolean canRead(String environment) { return client.configuredFor(environment); }
  @Override public boolean canSell(String environment) {
    return "sandbox".equals(environment) && canRead(environment)
        && BiledoConfiguration.sandboxCheckoutEnabled();
  }

  @Override public PurchaseDetails purchaseDetails(ExternalTicketSelection selection) {
    return options.details(selection);
  }

  @Override public java.util.function.Predicate<ExternalTicketSelection> availabilityCheck() {
    return new BiledoPeriodCatalog(client, () -> {})::available;
  }

  @Override public boolean isAvailable(ExternalTicketSelection selection) {
    var details = purchaseDetails(selection);
    return details.maximumQuantity() >= details.minimumQuantity();
  }

  @Override public Optional<BigDecimal> quote(ExternalTicketSelection selection, int quantity) {
    return quote(selection, quantity, new ExternalPurchaseData(null, null));
  }

  @Override public Optional<BigDecimal> quote(ExternalTicketSelection selection, int quantity, ExternalPurchaseData purchase) {
    return options.quote(selection, quantity, purchase);
  }

  public Optional<DraftVariant> draftVariant(UUID partner, UUID event, UUID term, UUID variant) {
    return draftVariant(partner, event, term, variant, null, null);
  }

  public Optional<DraftVariant> draftVariant(UUID partner, UUID event, UUID term, UUID variant, UUID group, UUID place) {
    try { return Optional.of(options.draft(partner, event, term, variant, group, place)); }
    catch (IllegalArgumentException failure) { return Optional.empty(); }
  }

  public record DraftVariant(ExternalTicketSelection selection, String name) {}

  @Override public String reserve(ExternalTicketSelection selection, int quantity, BigDecimal total) {
    return reserve(selection, quantity, total, new ExternalPurchaseData(null, null), UUID.randomUUID());
  }

  @Override public String reserve(ExternalTicketSelection selection, int quantity, BigDecimal total,
      ExternalPurchaseData purchase, UUID cartRef) {
    var cost = quote(selection, quantity, purchase).orElseThrow(() ->
        new IllegalArgumentException("Selection, regulations or availability changed"));
    if (cost.multiply(BigDecimal.valueOf(quantity)).compareTo(total) != 0) {
      throw new IllegalArgumentException("Purchase cost changed");
    }
    var lines = Json.createArrayBuilder();
    if (selection.numbered()) {
      purchase.places().forEach(place -> lines.add(Json.createObjectBuilder()
          .add("place_uuid", uuid(place)).add("pricelistitem_uuid", uuid(selection.variantRef())).add("quantity", 1)));
    } else {
      lines.add(Json.createObjectBuilder().add("place_uuid", uuid(selection.placeRef()))
          .add("pricelistitem_uuid", uuid(selection.variantRef())).add("quantity", quantity));
    }
    var group = Json.createObjectBuilder().add("partner_uuid", uuid(selection.partnerRef()))
        .add("term_uuid", uuid(selection.termRef())).add("places", lines);
    var rules = Json.createArrayBuilder();
    purchase.acceptedRegulations().keySet().stream().sorted().forEach(rules::add);
    var body = Json.createObjectBuilder().add("validation_amount", total).add("validation_ticket_number", quantity)
        .add("places", Json.createArrayBuilder().add(group)).add("accepted_regulations_uuids", rules);
    boolean held = selection.capacityLimited() || selection.numbered();
    if (held) {
      hold(selection, quantity, purchase, cartRef);
      body.add("cart_uuid", cartRef.toString());
    }
    // After a sent order request its outcome must be reconciled before releasing its cart.
    return uuid(object(client.write("PUT", "/order", body.build())).getString("uuid"));
  }

  private void hold(ExternalTicketSelection selection, int quantity, ExternalPurchaseData purchase, UUID cartRef) {
    var places = Json.createArrayBuilder();
    String endpoint;
    if (selection.numbered()) {
      endpoint = "/cart/numbered";
      purchase.places().forEach(place -> places.add(Json.createObjectBuilder()
          .add("place_uuid", uuid(place)).add("pricelistitem_uuid", uuid(selection.variantRef()))));
    } else {
      endpoint = "/cart/unnumbered";
      places.add(Json.createObjectBuilder().add("place_uuid", uuid(selection.placeRef()))
          .add("pricelistitems", Json.createArrayBuilder().add(Json.createObjectBuilder()
              .add("pricelistitem_uuid", uuid(selection.variantRef())).add("quantity", quantity))));
    }
    try {
      var result = object(client.write("POST", endpoint, Json.createObjectBuilder()
          .add("cart_uuid", cartRef.toString()).add("term_uuid", uuid(selection.termRef())).add("places", places).build()));
      Instant deadline = BiledoPurchaseOptions.date(result, "lifetime");
      if (!cartRef.toString().equals(result.getString("cart_uuid", null))
          || deadline == null || !deadline.isAfter(Instant.now())) throw new IllegalStateException("Missing active cart hold");
      var valid = object(client.read("/cart/" + cartRef + "/valid?partner_uuid=" + uuid(selection.partnerRef())));
      if (!cartRef.toString().equals(valid.getString("cart_uuid", null))) throw new IllegalStateException("Cart validation mismatch");
    } catch (RuntimeException failure) {
      try { releaseCart(selection, cartRef); }
      catch (RuntimeException releaseFailure) { failure.addSuppressed(releaseFailure); }
      throw failure;
    }
  }

  public void releaseCart(ExternalTicketSelection selection, UUID cartRef) {
    client.write("DELETE", "/cart/" + cartRef + "/cancel?partner_uuid=" + uuid(selection.partnerRef()), null);
  }

  @Override public Reservation inspect(String reference) {
    var order = object(client.read("/order/" + uuid(reference)));
    State state = switch (order.getInt("status", 0)) {
      case 1, 2 -> State.WAITING;
      case 100 -> State.ACCEPTED;
      case 101, 102 -> State.SETTLING;
      case 200, 300 -> State.PAID;
      case 3, 103, 104 -> State.REJECTED;
      default -> State.UNKNOWN;
    };
    var amount = order.getJsonNumber("amount");
    return new Reservation(state, BiledoPurchaseOptions.date(order, "duedate"),
        amount == null ? null : amount.bigDecimalValue());
  }

  @Override public void settle(String reference) { client.write("POST", "/order/" + uuid(reference) + "/payoff", null); }

  @Override public List<IssuedTicket> fetchTickets(String reference, ExternalTicketSelection selection) {
    return fetchTickets(reference, selection, new ExternalPurchaseData(null, null));
  }

  @Override public List<IssuedTicket> fetchTickets(String reference, ExternalTicketSelection selection, ExternalPurchaseData purchase) {
    var result = new ArrayList<IssuedTicket>();
    var seats = new HashSet<String>();
    for (var ticket : tickets(reference)) {
      var term = ticket.getJsonObject("term");
      var variant = ticket.getJsonObject("pricelistitem");
      var place = ticket.getJsonObject("place");
      String code = ticket.getString("code");
      String placeRef = place == null ? null : place.getString("uuid", null);
      if (!matches(ticket, "status", "sold") || !matches(term, "uuid", selection.termRef())
          || (variant != null && !matches(variant, "uuid", selection.variantRef()))
          || (!selection.numbered() && place != null && !selection.placeRef().equals(placeRef))
          || (selection.numbered() && (!purchase.places().contains(placeRef) || !seats.add(placeRef)))
          || !code.matches("[0-9]{16}|[0-9]{20}")) {
        throw new IllegalArgumentException("Ticket inconsistent with reservation");
      }
      result.add(new IssuedTicket(uuid(ticket.getString("uuid")), code, purchase.seatLabels().get(placeRef)));
    }
    if (selection.numbered() && seats.size() != purchase.places().size()) {
      throw new IllegalArgumentException("Incomplete numbered tickets");
    }
    return result;
  }

  @Override public void requestRefund(String orderRef, String ticketRef, String note) {
    client.write("POST", "/order/" + uuid(orderRef) + "/refund/" + uuid(ticketRef),
        Json.createObjectBuilder().add("note", note).build());
  }

  @Override public String ticketStatus(String orderRef, String ticketRef) {
    return tickets(orderRef).stream().filter(ticket -> ticketRef.equals(ticket.getString("uuid")))
        .map(ticket -> ticket.getString("status")).findFirst().orElseThrow();
  }

  private List<JsonObject> tickets(String orderRef) {
    return ((JsonArray) client.read("/order/" + uuid(orderRef) + "/tickets")).getValuesAs(JsonObject.class);
  }
  private static String uuid(String value) { return UUID.fromString(value).toString(); }
  private static JsonObject object(JsonValue value) { return (JsonObject) value; }
  private boolean matches(JsonObject value, String field, String expected) {
    return value != null && value.get(field) instanceof JsonString text && expected.equals(text.getString());
  }
}
