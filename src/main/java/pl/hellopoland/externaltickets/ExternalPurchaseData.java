package pl.hellopoland.externaltickets;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import java.io.StringReader;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Immutable customer choices stored before any reservation is sent. */
public record ExternalPurchaseData(List<String> places, Map<String, String> acceptedRegulations, Map<String, String> seatLabels) {
  public ExternalPurchaseData(List<String> places, Map<String, String> acceptedRegulations) {
    this(places, acceptedRegulations, Map.of());
  }
  public ExternalPurchaseData {
    places = places == null ? List.of() : List.copyOf(places);
    acceptedRegulations = acceptedRegulations == null ? Map.of() : Map.copyOf(acceptedRegulations);
    seatLabels = seatLabels == null ? Map.of() : Map.copyOf(seatLabels);
    if (places.size() > 20 || places.stream().distinct().count() != places.size()
        || acceptedRegulations.size() > 30) throw new IllegalArgumentException("Invalid purchase choices");
  }

  public String json() {
    var seats = Json.createArrayBuilder();
    places.stream().sorted().forEach(seats::add);
    var rules = Json.createObjectBuilder();
    new TreeMap<>(acceptedRegulations).forEach(rules::add);
    return Json.createObjectBuilder().add("places", seats).add("regulations", rules).build().toString();
  }

  public static ExternalPurchaseData fromJson(String value) {
    if (value == null) return new ExternalPurchaseData(null, null);
    try (var reader = Json.createReader(new StringReader(value))) {
      JsonObject object = reader.readObject();
      var seats = object.getJsonArray("places").getValuesAs(jakarta.json.JsonString.class).stream()
          .map(jakarta.json.JsonString::getString).toList();
      var rules = new TreeMap<String, String>();
      object.getJsonObject("regulations").forEach((key, version) ->
          rules.put(key, ((jakarta.json.JsonString) version).getString()));
      var labels = new TreeMap<String, String>();
      if (object.get("seatLabels") instanceof JsonObject names) {
        names.forEach((key, label) -> labels.put(key, ((jakarta.json.JsonString) label).getString()));
      }
      return new ExternalPurchaseData(seats, rules, labels);
    }
  }
}
