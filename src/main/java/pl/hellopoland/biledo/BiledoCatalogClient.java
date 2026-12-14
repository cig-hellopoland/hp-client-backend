package pl.hellopoland.biledo;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@ApplicationScoped
public class BiledoCatalogClient {
  private static final System.Logger LOG = System.getLogger(BiledoCatalogClient.class.getName());
  private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);
  private static final int PAGE_SIZE = 25;

  private static final HttpClient http = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(4))
      .followRedirects(HttpClient.Redirect.NEVER)
      .build();

  private AccessToken cachedToken;

  public JsonObject partners(int page) {
    return page("/partner", page, "uuid", "name", "available");
  }

  public JsonObject venues(UUID partner, int page) {
    return page("/venue?partner=" + partner, page, "uuid", "name", "city", "address", "desc");
  }

  public String environment() {
    return Config.load().environment();
  }

  public java.util.Optional<JsonObject> catalogRecord(UUID reference,
      java.util.function.IntFunction<JsonObject> source) {
    int page = 1;
    JsonObject result;
    do {
      result = source.apply(page++);
      for (JsonObject item : result.getJsonArray("items").getValuesAs(JsonObject.class)) {
        if (reference.toString().equals(item.getString("uuid"))) return java.util.Optional.of(item);
      }
    } while (result.getBoolean("hasMore"));
    return java.util.Optional.empty();
  }

  public JsonObject events(UUID partner, int page) {
    return page("/event?partner=" + partner, page, "uuid", "name", "available", "desc",
        "required_regulations_uuids");
  }

  public String eventDescription(UUID partner, UUID event) {
    var value = read("/event/" + event);
    if (!(value instanceof JsonObject source) || !event.toString().equals(source.getString("uuid", ""))
        || !partner.toString().equals(source.getString("partner_uuid", ""))) {
      throw new CatalogUnavailable(409, "Wydarzenie nie należy do wybranego partnera Biledo.");
    }
    return source.getString("desc", null);
  }

  public JsonObject terms(UUID partner, UUID event, int page) {
    return page("/term?partner=" + partner + "&event=" + event, page, "uuid", "start", "end",
        "available", "status", "venue_uuid");
  }

  public JsonObject prices(UUID term) {
    JsonValue termData = read("/term/" + term);
    if (!(termData instanceof JsonObject json)) {
      throw upstreamError("Invalid term", 200);
    }
    UUID priceList;
    try {
      priceList = UUID.fromString(json.getString("pricelist_uuid"));
    } catch (RuntimeException exception) {
      throw upstreamError("Invalid price list identifier", 200);
    }
    JsonArray items = selectFields(read("/pricelist/" + priceList + "/item"),
        "uuid", "name", "price", "suggested_sell_price", "minimum_quantity", "maximum_quantity", "place_groups");
    String setupRef = UUID.fromString(json.getString("placesetup_uuid")).toString();
    var places = termPlaces(term.toString(), (JsonObject) read("/placesetup/" + setupRef),
        readAll("/placesetup/" + setupRef + "/place").getValuesAs(JsonObject.class));
    var names = new java.util.HashMap<String, String>();
    ((JsonArray) read("/placesetup/" + setupRef + "/group")).getValuesAs(JsonObject.class)
        .forEach(group -> names.put(group.getString("uuid"), group.getString("name", "Grupa")));
    var result = Json.createArrayBuilder();
    for (var item : items.getValuesAs(JsonObject.class)) {
      var groups = item.getJsonArray("place_groups").getValuesAs(JsonString.class).stream().map(JsonString::getString).toList();
      var choices = Json.createArrayBuilder();
      var numberedGroups = new java.util.HashSet<String>();
      for (var place : places) {
        String group = place.getString("placegroup_uuid");
        if (!groups.contains(group) || JsonValue.FALSE.equals(place.get("available"))) continue;
        boolean numbered = place.getInt("type", 2) == 1;
        if (numbered && !numberedGroups.add(group)) continue;
        var choice = Json.createObjectBuilder().add("group", group).add("numbered", numbered)
            .add("label", names.getOrDefault(group, "Grupa") + (numbered ? " · miejsca numerowane" : " · bez numeracji"));
        if (!numbered) choice.add("place", place.getString("uuid"));
        choices.add(choice);
      }
      result.add(Json.createObjectBuilder(item).add("choices", choices));
    }
    return Json.createObjectBuilder().add("items", result).build();
  }

  boolean configuredFor(String environment) {
    try {
      return environment != null && environment.equals(Config.load().environment());
    } catch (CatalogUnavailable exception) {
      return false;
    }
  }

  JsonValue read(String path) {
    return get(path).body();
  }

  java.util.List<JsonObject> termPlaces(String term, JsonObject setup, java.util.List<JsonObject> places) {
    if (setup.getBoolean("no_place_limit", false) && places.stream().noneMatch(place -> place.getInt("type") == 1)) {
      return places;
    }
    var current = new java.util.HashMap<String, JsonObject>();
    ((JsonArray) read("/term/" + UUID.fromString(term) + "/place")).getValuesAs(JsonObject.class)
        .forEach(place -> current.put(place.getString("place_uuid"), place));
    return places.stream().filter(place -> current.containsKey(place.getString("uuid")))
        .map(place -> Json.createObjectBuilder(place)
            .add("placegroup_uuid", current.get(place.getString("uuid")).getString("placegroup_uuid"))
            .build()).toList();
  }

  JsonArray readAll(String path) {
    return readAll(path, 100);
  }

  JsonArray readAll(String path, int size) {
    var result = Json.createArrayBuilder();
    int page = 1;
    var seen = new java.util.HashSet<String>();
    CatalogResponse response;
    do {
      response = get(path + (path.contains("?") ? "&" : "?") + "limit="+size+"&pageno=" + page);
      if (!(response.body() instanceof JsonArray items)) throw upstreamError("Invalid catalog list", 200);
      for (JsonObject item : items.getValuesAs(JsonObject.class)) {
        if (!seen.add(item.getString("uuid"))) throw upstreamError("Repeated catalog record", 200);
      }
      items.forEach(result::add);
      if (response.total() >= 0 && (seen.size() > response.total() || items.isEmpty() && seen.size()<response.total()))
        throw upstreamError("Incomplete catalog list", 200);
      if (response.total() >= 0 ? seen.size()==response.total() : items.size()<size) break;
      if (page>=1000) throw upstreamError("Catalog page limit", 200);
      page++;
    } while (true);
    return result.build();
  }

  JsonValue write(String method, String path, JsonObject body) {
    Config config = Config.load();
    AccessToken token = accessToken(config);
    var payload = body == null ? HttpRequest.BodyPublishers.noBody()
        : HttpRequest.BodyPublishers.ofString(body.toString());
    HttpResponse<String> response = send(request(config, path)
        .header("Authorization", "Bearer " + token.value())
        .header("Content-Type", "application/json").method(method, payload));
    if (response.statusCode() < 200 || response.statusCode() >= 300) {
      throw upstreamError("Order request", response.statusCode());
    }
    return response.body().isBlank() ? JsonValue.NULL : json(response);
  }

  private JsonObject page(String path, int number, String... fields) {
    String separator = path.contains("?") ? "&" : "?";
    CatalogResponse response = get(path + separator + "limit=" + PAGE_SIZE + "&pageno=" + number);
    JsonArray items = selectFields(response.body(), fields);
    JsonObjectBuilder result = Json.createObjectBuilder().add("items", items).add("page", number)
        .add("pageSize", PAGE_SIZE);
    if (response.total() >= 0) {
      result.add("total", response.total())
          .add("hasMore", (long) number * PAGE_SIZE < response.total());
    } else {
      result.add("hasMore", items.size() == PAGE_SIZE);
    }
    return result.build();
  }

  private JsonArray selectFields(JsonValue body, String... fields) {
    if (!(body instanceof JsonArray rows)) {
      throw upstreamError("Invalid catalog page", 200);
    }
    JsonArrayBuilder result = Json.createArrayBuilder();
    for (JsonValue value : rows) {
      if (!(value instanceof JsonObject row) || !(row.get("uuid") instanceof JsonString)) {
        throw upstreamError("Invalid catalog record", 200);
      }
      JsonObjectBuilder filtered = Json.createObjectBuilder();
      for (String field : fields) {
        if (row.containsKey(field)) {
          filtered.add(field, row.get(field));
        }
      }
      result.add(filtered);
    }
    return result.build();
  }

  private CatalogResponse get(String path) {
    Config config = Config.load();
    AccessToken token = accessToken(config);
    HttpResponse<String> response = authorizedGet(config, path, token);
    if (response.statusCode() == 401) {
      invalidate(token);
      response = authorizedGet(config, path, accessToken(config));
    }
    if (response.statusCode() != 200) {
      throw upstreamError("Catalog request", response.statusCode());
    }
    long total;
    try {
      total = response.headers().firstValueAsLong("x-total-count").orElse(-1);
    } catch (NumberFormatException exception) {
      total = -1;
    }
    return new CatalogResponse(json(response), total);
  }

  private HttpResponse<String> authorizedGet(Config config, String path, AccessToken token) {
    return send(request(config, path).header("Authorization", "Bearer " + token.value()).GET());
  }

  private synchronized AccessToken accessToken(Config config) {
    Instant now = Instant.now();
    if (cachedToken != null && cachedToken.refreshAt().isAfter(now)) {
      return cachedToken;
    }

    String json = Json.createObjectBuilder()
        .add("grant_type", "client_credentials")
        .add("client_id", config.clientId())
        .add("client_secret", config.clientKey())
        .build().toString();
    HttpResponse<String> response = send(request(config, "/access_token")
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(json)));
    if (response.statusCode() != 200) {
      throw upstreamError("Token request", response.statusCode());
    }
    if (!(json(response) instanceof JsonObject body)) {
      throw upstreamError("Invalid token response", 200);
    }
    if (!(body.get("access_token") instanceof JsonString token) || token.getString().isBlank()) {
      throw upstreamError("Missing access token", 200);
    }
    // Biledo documents a 15 minute token lifetime. Refresh a minute early.
    cachedToken = new AccessToken(token.getString(), now.plus(Duration.ofMinutes(14)));
    return cachedToken;
  }

  private synchronized void invalidate(AccessToken rejected) {
    if (cachedToken == rejected) {
      cachedToken = null;
    }
  }

  private HttpRequest.Builder request(Config config, String path) {
    return HttpRequest.newBuilder(URI.create(config.baseUrl() + path))
        .timeout(REQUEST_TIMEOUT)
        .header("Accept", "application/json");
  }

  private HttpResponse<String> send(HttpRequest.Builder request) {
    try {
      return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw upstreamError("Interrupted request", 0);
    } catch (IOException exception) {
      throw upstreamError("Connection failure: " + exception.getClass().getSimpleName(), 0);
    }
  }

  private JsonValue json(HttpResponse<String> response) {
    try (var reader = Json.createReader(new StringReader(response.body()))) {
      return reader.readValue();
    } catch (RuntimeException exception) {
      throw upstreamError("Invalid JSON response", response.statusCode());
    }
  }

  private CatalogUnavailable upstreamError(String operation, int status) {
    LOG.log(System.Logger.Level.WARNING, "Biledo: {0} (HTTP {1})", operation, status);
    return new CatalogUnavailable(status == 429 ? 429 : 502, "Biledo nie udostępniło danych katalogu. Spróbuj ponownie.");
  }

  private record CatalogResponse(JsonValue body, long total) {}

  private record AccessToken(String value, Instant refreshAt) {}

  private record Config(String environment, String baseUrl, String clientId, String clientKey) {
    static Config load() {
      String environment = BiledoConfiguration.value("biledo.environment", "BILEDO_ENVIRONMENT");
      String id = BiledoConfiguration.value("biledo.clientUuid", "BILEDO_CLIENT_UUID");
      String key = BiledoConfiguration.value("biledo.clientKey", "BILEDO_CLIENT_KEY");
      if (id == null || id.isBlank() || key == null || key.isBlank()) {
        throw notConfigured();
      }
      String baseUrl = switch (environment == null ? "" : environment) {
        case "sandbox" -> "https://api.b2b.sandbox.biledo.com/shop/v1";
        case "production" -> "https://api.b2b.biledo.com/shop/v1";
        default -> throw notConfigured();
      };
      return new Config(environment, baseUrl, id, key);
    }

    private static CatalogUnavailable notConfigured() {
      return new CatalogUnavailable(503, "Katalog Biledo nie jest skonfigurowany w tym środowisku.");
    }
  }

  @jakarta.ejb.ApplicationException(rollback = true)
  public static class CatalogUnavailable extends RuntimeException {
    private final int status;

    CatalogUnavailable(int status, String message) {
      super(message);
      this.status = status;
    }

    public int status() {
      return status;
    }
  }
}
