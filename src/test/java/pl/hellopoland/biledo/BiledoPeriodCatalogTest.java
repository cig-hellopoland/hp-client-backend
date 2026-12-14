package pl.hellopoland.biledo;

import jakarta.json.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;
import static pl.hellopoland.biledo.BiledoExtendedSalesTest.*;

public class BiledoPeriodCatalogTest {
  static final String VENUE=UUID.randomUUID().toString();
  static final String OTHER=UUID.randomUUID().toString();
  static final String LIST=UUID.randomUUID().toString();
  static final String SECOND_LIST=UUID.randomUUID().toString();
  static final Instant START=Instant.parse("2090-03-10T09:00:00Z");
  static final BiledoPeriodCatalog.Target TARGET=new BiledoPeriodCatalog.Target("sandbox",PARTNER,VENUE,55L);
  static class Fixture extends BiledoCatalogClient {
    Map<String,Integer> calls=new ConcurrentHashMap<>();
    boolean fail;
    @Override public String environment(){return "sandbox";}
    @Override public JsonObject venues(UUID ref,int page) {
      return Json.createObjectBuilder().add("items",Json.createArrayBuilder()
          .add(Json.createObjectBuilder().add("uuid",VENUE))).add("hasMore",false).build();
    }
    @Override JsonArray readAll(String path,int size) {
      assertEquals("/term?partner="+PARTNER,path);
      calls.merge(path,1,Integer::sum);
      var terms=Json.createArrayBuilder();
      for(int n=0;n<317;n++) {
        var builder=Json.createObjectBuilder().add("uuid",new UUID(2,n).toString())
            .add("event_uuid",EVENT).add("partner_uuid",PARTNER)
            .add("start",START.plusSeconds(1800L*n).toString()).add("placesetup_uuid",SETUP)
            .add("status",n==315?2:1).add("available",n!=316).add("pricelist_uuid",n<238?LIST:SECOND_LIST);
        if(n!=314) builder.add("venue_uuid",n==313?OTHER:VENUE);
        terms.add(builder);
      }
      return terms.build();
    }
    @Override JsonArray readAll(String path) {
      calls.merge(path,1,Integer::sum);
      if(path.startsWith("/event?")) return Json.createArrayBuilder().add(event())
          .add(Json.createObjectBuilder().add("uuid",OTHER)).build();
      if(path.endsWith("/place")) return Json.createArrayBuilder().add(Json.createObjectBuilder()
          .add("uuid",FIRST).add("type",2).add("placegroup_uuid",GROUP)).build();
      throw new AssertionError(path);
    }
    JsonObject event(){return Json.createObjectBuilder().add("uuid",EVENT).add("name","Muzeum")
        .add("partner_uuid",PARTNER).build();}
    @Override JsonValue read(String path) {
      calls.merge(path,1,Integer::sum);
      if(path.equals("/event/"+EVENT)) return event();
      if(path.equals("/placesetup/"+SETUP)) return Json.createObjectBuilder().add("no_place_limit",true).build();
      if(path.endsWith("/group")) return Json.createArrayBuilder().add(Json.createObjectBuilder().add("uuid",GROUP)).build();
      if(path.endsWith("/item")) {
        if(fail && path.contains(SECOND_LIST)) throw new IllegalStateException("502");
        var items=Json.createArrayBuilder();
        for(String id:List.of(FIRST,SECOND)) items.add(Json.createObjectBuilder().add("uuid",id).add("price","7.50")
            .add("name","Bilet").add("suggested_sell_price",path.contains(LIST)&&id.equals(FIRST)?10:0)
            .add("place_groups",Json.createArrayBuilder().add(GROUP)));
        return items.build();
      }
      throw new AssertionError(path);
    }
  }

  static class Limited extends Fixture {
    final AtomicInteger active=new AtomicInteger(), peak=new AtomicInteger();
    int delay;
    int failAt=-1;
    boolean throttle;
    @Override JsonValue read(String path) {
      if (path.equals("/placesetup/"+SETUP)) return Json.createObjectBuilder().add("no_place_limit",false).build();
      if (path.startsWith("/term/") && path.endsWith("/place")) {
        int n=(int)UUID.fromString(path.split("/")[2]).getLeastSignificantBits();
        calls.merge(path,1,Integer::sum);
        peak.accumulateAndGet(active.incrementAndGet(),Math::max);
        try {
          if (delay>0) Thread.sleep(delay);
          if (n==failAt) throw new CatalogUnavailable(throttle?429:502,"test");
          return Json.createArrayBuilder().add(Json.createObjectBuilder().add("place_uuid",FIRST)
              .add("placegroup_uuid",GROUP).add("available_places",15)).build();
        } catch (InterruptedException stopped) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException(stopped);
        } finally { active.decrementAndGet(); }
      }
      return super.read(path);
    }
  }

  BiledoPeriodCatalog.Result runSample(Limited data,int workers) {
    var owner=Thread.currentThread();
    var seen=new ArrayList<Integer>();
    try (var pool=Executors.newFixedThreadPool(6)) {
      var catalog=new BiledoPeriodCatalog(data,(checked,total)->{
        assertSame(owner,Thread.currentThread());
        assertEquals(309,total);
        seen.add(checked);
      },pool,workers);
      var result=catalog.scan(TARGET,LocalDate.of(2090,3,1),LocalDate.of(2090,5,29),START.plusSeconds(3*1800));
      assertEquals(java.util.stream.IntStream.rangeClosed(0,309).boxed().toList(),seen);
      assertTrue(data.calls.values().stream().allMatch(n->n==1));
      assertEquals(309,data.calls.keySet().stream().filter(k->k.startsWith("/term/")).count());
      return result;
    }
  }

  private List<List<Object>> signature(BiledoPeriodCatalog.Result result) {
    return result.events().stream().flatMap(event -> event.lines().stream()).map(line -> {
      var s=line.selection();
      return Arrays.<Object>asList(s.providerCode(),s.environment(),s.partnerRef(),s.eventRef(),s.venueRef(),
          s.termRef(),s.placeRef(),s.variantRef(),s.entryAt(),s.numbered(),s.capacityLimited(),s.placeGroupRef(),
          line.name(),line.group(),line.rule(),line.cost(),line.suggested(),line.priceList());
    }).toList();
  }

  @Test public void boundedReadsPreserveAll618VariantsInOrder() {
    var sequential=new Limited();
    var parallel=new Limited();
    sequential.delay=parallel.delay=7;
    long before=System.nanoTime();
    var first=runSample(sequential,1);
    long middle=System.nanoTime();
    var second=runSample(parallel,3);
    long end=System.nanoTime();
    System.out.printf("BILEDO_SAMPLE_309 serial_ms=%d parallel_ms=%d peak=%d%n",
        (middle-before)/1000000,(end-middle)/1000000,parallel.peak.get());
    assertEquals(618,second.events().getFirst().lines().size());
    assertEquals(signature(first),signature(second));
    assertEquals(1,sequential.peak.get());
    assertTrue(parallel.peak.get()>1 && parallel.peak.get()<=3);
  }

  @Test public void isolatedFailureSkipsOnlyThatEntryAndRateLimitStopsScan() {
    var data=new Limited();
    data.failAt=11;
    var event=runSample(data,4).events().getFirst();
    assertEquals(1,event.errors());
    assertEquals(616,event.lines().size());
    var throttled=new Limited();
    throttled.throttle=true;
    throttled.failAt=4;
    try { runSample(throttled,3); fail("rate limit ignored"); }
    catch (RuntimeException expected) { assertTrue(throttled.calls.size()>0); }
    assertTrue(throttled.calls.keySet().stream().filter(k->k.startsWith("/term/")).count()<=3);
  }

  @Test public void twoPricesPerSlotBecomeFourRulesAndOneSharedCalendar() {
    var upstream=new Fixture();
    var catalog=new BiledoPeriodCatalog(upstream,()->{});
    var result=catalog.scan(TARGET,LocalDate.of(2090,3,1),LocalDate.of(2090,3,31),START.minusSeconds(1));
    assertEquals(1,result.otherVenues());
    assertEquals(1,result.unassigned());
    assertEquals(1,result.noDates());
    assertEquals(2,result.unavailable());
    var lines=result.events().getFirst().lines();
    assertEquals(626,lines.size());
    assertEquals(4,lines.stream().map(l->l.rule()).distinct().count());
    assertEquals(388,lines.stream().filter(l->l.suggested()==0).count());
    assertTrue(lines.stream().allMatch(l->l.cost()==750));
    for(var line:lines) assertTrue(catalog.available(line.selection()));
    assertTrue(upstream.calls.toString(),upstream.calls.values().stream().allMatch(n->n==1));
  }

  @Test public void failedListDoesNotCancelOtherTermsOrRetryPerSlot() {
    var upstream=new Fixture();
    upstream.fail=true;
    var event=new BiledoPeriodCatalog(upstream,()->{}).scan(TARGET,LocalDate.of(2090,3,1),
        LocalDate.of(2090,3,31),START).events().getFirst();
    assertEquals(75,event.errors());
    assertEquals(474,event.lines().size());
    assertEquals(Integer.valueOf(1),upstream.calls.get("/pricelist/"+SECOND_LIST+"/item"));
  }
}
