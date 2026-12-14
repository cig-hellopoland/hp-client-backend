package pl.hellopoland.externaltickets;

import jakarta.json.*;
import jakarta.persistence.*;
import java.lang.reflect.Proxy;
import java.time.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import pl.hellopoland.biledo.BiledoPeriodCatalog.*;
import pl.hellopoland.exception.conflict.ConflictingException;

public class PeriodImportTest {
  @org.junit.Test public void retryDoesNotDisplayPreviousCounters() {
    var old=jakarta.json.Json.createObjectBuilder().add("progress",4).add("checkedTerms",309)
        .add("totalTerms",309).add("checkedAt","old").add("decisions",jakarta.json.JsonValue.EMPTY_JSON_OBJECT).build();
    var next=PeriodJobs.resetProgress(old).build();
    org.junit.Assert.assertEquals(0,next.getInt("progress"));
    org.junit.Assert.assertTrue(next.containsKey("decisions"));
    org.junit.Assert.assertEquals(2,next.size());
  }
  private final List<ExternalTicketOption> db=new ArrayList<>();
  private final UUID id=UUID.randomUUID();
  private final Target target=new Target("sandbox","p","venue",12L);
  private final Instant start=Instant.parse("2090-06-11T22:30:00Z");
  private PeriodJobs.Job job(String action) {
    return new PeriodJobs.Job(id,target,"RUNNING",action,4,JsonValue.EMPTY_JSON_OBJECT);
  }
  private Line line(int n,String rule) {
    var selection=new ExternalTicketSelection("BILEDO","sandbox","p","e","venue","term"+n,"place","item",
        start.plusSeconds(n*86400L)).withPlaces(false,false,"group");
    return new Line(selection,"Bilet","Sala",rule,800,1000,"list");
  }
  private Event event(Line... lines) { return new Event("e","Muzeum",null,List.of(lines),0,0); }
  private JsonObject approved(Event event, int price, JsonArray exclude) {
    var row=service().process(job("PREVIEW"),event,null,false);
    var choice=Json.createObjectBuilder().add("event","e").add("prices",Json.createObjectBuilder().add("a",price))
        .add("exclude",exclude);
    return PeriodJobs.decisions(Json.createArrayBuilder().add(row).build(),
        Json.createArrayBuilder().add(choice).build()).getJsonObject("e");
  }
  private PeriodOffers service() {
    var svc=new PeriodOffers();
    svc.links=new ExternalCatalogLinks(){
      @Override public void requireLinkedTarget(String p,String env,String partner,String venue,long sight) {
        assertEquals(12L,sight);
      }
    };
    svc.conflicts=new ExternalCatalogConflicts(){
      @Override public Review offers(long s,String name,ExternalTicketSelection ref,String search) {
        return db.isEmpty()?new Review(List.of(),"token",null,false)
            :new Review(List.of(new Candidate(15,"Muzeum","",true,null)),"token",15L,false);
      }
    };
    svc.catalog=new ExternalOfferCatalog(){
      @Override public Result ensure(long s,Long offer,String name,ExternalTicketSelection ref,String desc,String token) {
        return new Result(15,offer==null);
      }
    };
    var query=Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{TypedQuery.class},
        (proxy,m,args)->switch(m.getName()){
          case "setParameter","setLockMode" -> proxy;
          case "getResultList" -> db;
          case "getSingleResult" -> 1;
          default -> throw new AssertionError(m);
        });
    svc.em=(EntityManager)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{EntityManager.class},
        (proxy,m,args)->switch(m.getName()) {
          case "createNativeQuery" -> Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{Query.class},
              (self,method,params)->switch(method.getName()){
                case "setParameter" -> self;
                case "getResultList" -> List.of(1);
                case "getSingleResult" -> 1;
                default -> throw new AssertionError(method);
              });
          case "createQuery" -> query;
          case "find" -> new pl.hellopoland.bo.SightEvent();
          case "persist" -> db.add((ExternalTicketOption)args[0]);
          default -> throw new AssertionError(m);
        });
    return svc;
  }

  @Test public void resumePreservesManualEditsExclusionsAndApprovedPrices() {
    var svc=service();
    var initial=event(line(0,"a"),line(1,"a"),line(2,"a"));
    var decision=approved(initial,1199,Json.createArrayBuilder().add("2090-06-13").build());
    assertEquals(2,svc.process(job("SAVE"),initial,decision,false).getInt("created"));
    assertTrue(db.stream().noneMatch(o->o.enabled));
    assertEquals(0,svc.process(job("SAVE"),initial,decision,false).getInt("created"));
    db.getFirst().retailPriceMinor=1400;
    db.getFirst().periodImportId=null;
    db.getFirst().periodRule=null;
    var extended=event(line(0,"a"),line(1,"a"),line(2,"a"),line(3,"a"),line(4,"b"));
    assertEquals(1,svc.process(job("ENABLE"),extended,decision,true).getInt("enabled"));
    assertEquals(2,db.size());
    var result=svc.process(job("REPEAT"),extended,decision,true);
    assertEquals(1,result.getInt("created"));
    assertEquals(1,result.getInt("pending"));
    assertEquals(3,db.size());
    assertFalse(db.getFirst().enabled);
    assertEquals(1400,db.getFirst().retailPriceMinor);
    assertTrue(db.getLast().enabled);
    assertEquals(1199,db.getLast().retailPriceMinor);
    assertEquals(1,svc.process(job("REPEAT"),event(line(3,"different")),decision,true).getInt("changed"));
    assertFalse(db.getLast().enabled);
    assertEquals("REVIEW",db.getLast().syncStatus);
  }

  @Test(expected=ConflictingException.class) public void rejectsZeroPriceBeforeWriting() {
    approved(event(line(0,"a")),0,JsonValue.EMPTY_JSON_ARRAY);
  }

  @Test public void queuedViewDoesNotRetainOldPreviewOrExposeDecisions() {
    var data=Json.createObjectBuilder().add("decisions",Json.createObjectBuilder())
        .add("events",Json.createArrayBuilder()).build();
    var view=new PeriodJobs.Job(id,target,"RUNNING","SAVE",7,data).view();
    assertFalse(view.containsKey("events"));
    assertFalse(view.containsKey("decisions"));
    assertEquals(7,view.getInt("revision"));
  }

  @Test public void windowRollsOverYearAndFixedRangeStaysFixed() {
    var now=LocalDate.of(2026,12,13);
    var body=Json.createObjectBuilder().add("days",90).add("from",now.toString()).add("to",now.toString()).build();
    assertEquals(now.plusDays(89),PeriodJobs.window(body,now)[1]);
    assertEquals(now.plusDays(90),PeriodJobs.window(body,now.plusDays(1))[1]);
    assertEquals(now,PeriodJobs.window(Json.createObjectBuilder(body).add("days",0).build(),now.plusDays(1))[1]);
  }
}
