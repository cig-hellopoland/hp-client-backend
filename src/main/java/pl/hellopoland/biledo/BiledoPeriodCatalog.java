package pl.hellopoland.biledo;

import jakarta.json.*;
import pl.hellopoland.externaltickets.ExternalTicketSelection;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import java.util.concurrent.*;

import static pl.hellopoland.biledo.BiledoPurchaseOptions.*;

/** A bounded-lifetime view of the supplier. Never shared with checkout or another job. */
@jakarta.enterprise.inject.Vetoed
public final class BiledoPeriodCatalog extends BiledoCatalogClient {
  public static final ZoneId WARSAW = ZoneId.of("Europe/Warsaw");
  private final BiledoCatalogClient upstream;
  private final Map<String,CompletableFuture<JsonValue>> cache = new ConcurrentHashMap<>();
  private final Executor executor;
  private final int parallelism;
  private volatile boolean limited;
  private final Map<String,Map<String,JsonObject>> terms = new HashMap<>();
  private final BiledoPurchaseOptions options = new BiledoPurchaseOptions();
  @FunctionalInterface public interface Progress { void report(int checked, int total); }
  private final Progress progress;

  public BiledoPeriodCatalog(BiledoCatalogClient upstream, Runnable heartbeat) {
    this(upstream, (checked,total) -> heartbeat.run(), Runnable::run, 1);
  }

  public static int readLimit(String environment) {
    String value = BiledoConfiguration.value("biledo.period.parallelism", "BILEDO_PERIOD_PARALLELISM");
    if (value == null || value.isBlank()) return "sandbox".equals(environment) ? 3 : 1;
    return value.matches("[1-4]") ? Integer.parseInt(value) : 1;
  }

  public BiledoPeriodCatalog(BiledoCatalogClient upstream, Progress progress, Executor executor, int parallelism) {
    this.upstream = upstream;
    this.progress = progress;
    this.parallelism = Math.clamp(parallelism, 1, 4);
    this.executor = this.parallelism == 1 ? Runnable::run : executor;
    options.client = this;
  }

  @Override public String environment() { return upstream.environment(); }

  private JsonValue cached(String key, Supplier<JsonValue> load) {
    // One request per shared resource, including failures. Never hold a map lock during HTTP.
    var pending = cache.get(key);
    if (pending == null) {
      var mine = new CompletableFuture<JsonValue>();
      pending = cache.putIfAbsent(key, mine);
      if (pending == null) {
        try {
          if (limited) throw new IllegalStateException("Biledo rate limit");
          var value = load.get();
          mine.complete(value);
          return value;
        } catch (RuntimeException | Error failure) {
          if (failure instanceof CatalogUnavailable problem && problem.status() == 429) limited = true;
          mine.completeExceptionally(failure);
          throw failure;
        }
      }
    }
    return pending.join();
  }

  @Override JsonValue read(String path) {
    return cached(path, () -> upstream.read(path));
  }
  @Override JsonArray readAll(String path) {
    return (JsonArray) cached("all:"+path, () -> upstream.readAll(path));
  }

  private Map<String,JsonObject> calendar(String partner) {
    return terms.computeIfAbsent(partner, p -> {
      var index = new LinkedHashMap<String,JsonObject>();
      var url = "/term?partner="+uuid(p);
      var rows = (JsonArray)cached(url, () -> upstream.readAll(url,1000));
      for (JsonObject term : rows.getValuesAs(JsonObject.class)) {
        String id = uuid(term.getString("uuid"));
        if (text(term,"partner_uuid")==null) term=object(read("/term/"+id));
        if (!p.equals(term.getString("partner_uuid","")) || !id.equals(term.getString("uuid")))
          throw new IllegalArgumentException("Invalid partner or term");
        if (index.put(id,term)!=null) throw new IllegalArgumentException("Duplicate term");
        cache.put("/term/"+id,CompletableFuture.completedFuture(term));
      }
      return index;
    });
  }

  public boolean available(ExternalTicketSelection selection) {
    if (!calendar(selection.partnerRef()).containsKey(selection.termRef())) return false;
    try {
      var detail = options.details(selection);
      return detail.maximumQuantity() >= detail.minimumQuantity();
    } catch (IllegalArgumentException invalid) { return false; }
  }

  public record Target(String environment, String partner, String venue, long sight) {}
  public record Line(ExternalTicketSelection selection, String name, String group, String rule,
                     int cost, int suggested, String priceList) {}
  public record Event(String ref, String name, String description, List<Line> lines,
                      int errors, int datesWithoutPrices) {}
  public record Result(List<Event> events, int unassigned, int otherVenues, int noDates,
                       int unavailable, String lastDate) {}

  public static LocalDate day(Instant t) { return t.atZone(WARSAW).toLocalDate(); }

  static int money(JsonObject item, String field) {
    if (!item.containsKey(field) || item.isNull(field)) return 0;
    var value = item.get(field);
    return new BigDecimal(value instanceof JsonString s ? s.getString().replace(',','.') : value.toString())
        .movePointRight(2).intValueExact();
  }

  static String hash(Object... fields) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(Arrays.deepToString(fields).getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
  }

  private List<Line> expand(Target target, String event, JsonObject term, String rulesVersion) {
    var result = new ArrayList<Line>();
    var ref = UUID.fromString(term.getString("uuid"));
    var items = prices(ref).getJsonArray("items").getValuesAs(JsonObject.class);
    for (var item : items) {
      int cost = money(item,"price");
      int suggested = money(item,"suggested_sell_price");
      if (cost < 0 || !item.containsKey("price") || item.isNull("price")) throw new IllegalArgumentException();
      for (JsonObject choice : item.getJsonArray("choices").getValuesAs(JsonObject.class)) {
        String group = choice.getString("group");
        var draft = options.draft(UUID.fromString(target.partner), UUID.fromString(event), ref,
            UUID.fromString(item.getString("uuid")), UUID.fromString(group),
            choice.containsKey("place") ? UUID.fromString(choice.getString("place")) : null);
        var s = draft.selection();
        if (!target.venue.equals(s.venueRef()) || !target.environment.equals(s.environment())
            || draft.name().length()>255 || draft.name().isBlank()) throw new IllegalArgumentException();
        String key = hash(target, event, term.getString("pricelist_uuid"), term.getString("placesetup_uuid"),
            s.variantRef(), group, s.numbered(), s.capacityLimited(), s.numbered() ? "" : s.placeRef(),
            cost, suggested, draft.name(), rulesVersion, item.get("minimum_quantity"), item.get("maximum_quantity"));
        result.add(new Line(s,draft.name(),choice.getString("label"),key,cost,suggested,term.getString("pricelist_uuid")));
      }
    }
    return result;
  }

  public Result scan(Target target, LocalDate from, LocalDate to, Instant now) {
    if (!environment().equals(target.environment)) throw new IllegalArgumentException("Environment changed");
    var partner = UUID.fromString(target.partner);
    if (upstream.catalogRecord(UUID.fromString(target.venue), page -> upstream.venues(partner,page)).isEmpty())
      throw new IllegalArgumentException("Unknown venue");
    var events = upstream.readAll("/event?partner="+partner);
    var byEvent = new LinkedHashMap<String,List<JsonObject>>();
    int missing=0, other=0, inactive=0, empty=0;
    LocalDate last=null;
    for (var term : calendar(target.partner).values()) {
      Instant start = date(term,"start");
      if (start==null || !start.isAfter(now) || term.getInt("status",1)!=1 || !term.getBoolean("available",false)) {
        inactive++; continue;
      }
      if (text(term,"venue_uuid")==null) { missing++; continue; }
      if (!target.venue.equals(text(term,"venue_uuid"))) { other++; continue; }
      LocalDate d=day(start);
      if (last==null || d.isAfter(last)) last=d;
      if (d.isBefore(from) || d.isAfter(to)) continue;
      byEvent.computeIfAbsent(uuid(term.getString("event_uuid")), k -> new ArrayList<>()).add(term);
    }
    int total=byEvent.values().stream().mapToInt(List::size).sum(), checked=0;
    progress.report(0,total);
    var out = new ArrayList<Event>();
    for (var e : events.getValuesAs(JsonObject.class)) {
      String ref=uuid(e.getString("uuid"));
      var dates=byEvent.remove(ref);
      if (dates==null) { empty++; continue; }
      String name=e.getString("name","").strip();
      int errors=0, noPrices=0;
      var lines=new ArrayList<Line>();
      String description=null;
      String version;
      try {
        JsonObject detail=object(read("/event/"+ref));
        if (!target.partner.equals(detail.getString("partner_uuid")) || !ref.equals(detail.getString("uuid"))
            || name.isBlank() || name.length()>255 || JsonValue.FALSE.equals(e.get("available")))
          throw new IllegalArgumentException();
        description=text(detail,"desc");
        var identity=new ExternalTicketSelection("BILEDO",environment(),target.partner,ref,target.venue,null,null,null,null);
        version=hash(options.regulations(identity).stream().map(r->r.reference()+":"+r.version()).sorted().toList());
      } catch (RuntimeException failedEvent) {
        if (limited) throw failedEvent;
        checked += dates.size();
        progress.report(checked,total);
        out.add(new Event(ref,name,description,lines,dates.size(),0));
        continue;
      }
      // Only supplier reads run concurrently. Consume in calendar order on the EJB thread.
      var window = new ArrayDeque<CompletableFuture<List<Line>>>();
      var iterator = dates.iterator();
      while (iterator.hasNext() || !window.isEmpty()) {
        if (limited) throw new IllegalStateException("Biledo rate limit");
        while (iterator.hasNext() && window.size() < parallelism) {
          var term = iterator.next();
          window.add(CompletableFuture.supplyAsync(() -> expand(target,ref,term,version),executor));
        }
        try {
          var choices = window.remove().join();
          if (choices.isEmpty()) noPrices++;
          lines.addAll(choices);
        } catch (CompletionException failedTerm) {
          if (limited || failedTerm.getCause() instanceof Error) throw failedTerm;
          errors++;
        }
        progress.report(++checked,total);
      }
      out.add(new Event(ref,name,description,lines,errors,noPrices));
    }
    if (!byEvent.isEmpty()) throw new IllegalStateException("Missing event in partner catalog");
    return new Result(out,missing,other,empty,inactive,last==null ? "" : last.toString());
  }
}
