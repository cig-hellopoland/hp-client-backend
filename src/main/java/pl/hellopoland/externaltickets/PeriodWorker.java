package pl.hellopoland.externaltickets;

import jakarta.annotation.security.RunAs;
import jakarta.ejb.*;
import jakarta.inject.Inject;
import jakarta.json.*;
import java.time.*;
import java.util.*;
import pl.hellopoland.biledo.*;
import pl.hellopoland.exception.conflict.ConflictingException;
import static pl.hellopoland.biledo.BiledoPeriodCatalog.WARSAW;

@Singleton
@RunAs("admin")
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class PeriodWorker {
  @Inject PeriodJobs jobs;
  @Inject PeriodOffers offers;
  @Inject BiledoCatalogClient client;
  private static final System.Logger LOG=System.getLogger(PeriodWorker.class.getName());

  @Schedule(second="*/10",minute="*",hour="*",persistent=false)
  public void tick() {
    String env;
    try { env=client.environment(); } catch (BiledoCatalogClient.CatalogUnavailable unavailable) { return; }
    var job=jobs.claim(env);
    if (job==null) return;
    try { run(job); }
    catch (RuntimeException failure) {
      LOG.log(System.Logger.Level.WARNING,"Biledo job {0}: {1}",job.id(),failure.getClass().getSimpleName());
      var next=job.data().getBoolean("repeat")?Instant.now().plusSeconds(3600):null;
      var data=Json.createObjectBuilder(job.data()).remove("events").add("next",next==null?"":next.toString())
          .add("message","Odczyt lub zapis nie powiódł się. Sprawdź powiązanie i ponów zadanie.").build();
      jobs.save(job,"ERROR",job.action(),data,next);
    }
  }

  @jakarta.annotation.Resource(lookup="java:comp/DefaultManagedExecutorService")
  jakarta.enterprise.concurrent.ManagedExecutorService executor;

  void run(PeriodJobs.Job job) {
    var old=job.data();
    var today=LocalDate.now(WARSAW);
    boolean rolling="PREVIEW".equals(job.action()) || ("REPEAT".equals(job.action()) && old.getBoolean("repeat"));
    var range=PeriodJobs.window(rolling?old:Json.createObjectBuilder(old).add("days",0).build(),today);
    var start=range[0].isBefore(today)?today:range[0];
    if (start.isAfter(range[1])) {
      jobs.save(job,"DONE",job.action(),Json.createObjectBuilder(old).remove("events").add("next","").add("repeat",false)
          .add("message","Zakończono wybrany okres.").build(),null);
      return;
    }
    long[] last={System.nanoTime()};
    int[] count={-1};
    var catalog=new BiledoPeriodCatalog(client,(checked,total)->{
      if (count[0]<0 || checked==total || System.nanoTime()-last[0]>=3_000_000_000L) {
        jobs.pulse(job,0,checked,total);
        count[0]=total;
        last[0]=System.nanoTime();
      }
    },executor,BiledoPeriodCatalog.readLimit(job.target().environment()));
    var result=catalog.scan(job.target(),start,range[1],Instant.now());
    var decisions=old.getJsonObject("decisions");
    boolean preview=decisions==null;
    boolean activate=job.action().equals("ENABLE") || old.getBoolean("autoEnable",false);
    var rows=Json.createArrayBuilder();
    var missing=new HashSet<String>();
    if (!preview) missing.addAll(decisions.keySet());
    int progress=0, flags=0, written=0, activated=0;
    for (var event:result.events()) {
      if (!preview && !missing.remove(event.ref())) continue;
      jobs.pulse(job,progress,count[0],count[0]);
      JsonObject row;
      try {
        row=offers.process(job,event,preview?null:decisions.getJsonObject(event.ref()),activate);
        if (row.getBoolean("blocked") || row.getInt("errors")>0 || row.getInt("noPrices")>0 ||
            row.getInt("changed")>0 || row.getInt("pending",0)>0 || row.getInt("count")==0) flags++;
        written+=row.getInt("created",0);
        activated+=row.getInt("enabled",0);
      } catch (RuntimeException e) {
        flags++;
        LOG.log(System.Logger.Level.WARNING,"Biledo job {0} event {1}: {2}",job.id(),event.ref(),e.getClass().getSimpleName());
        String reason=e instanceof ConflictingException ? e.getMessage() : "Błąd przetwarzania oferty. Ponów po sprawdzeniu danych.";
        row=Json.createObjectBuilder().add("event",event.ref()).add("name",event.name()).add("blocked",true)
            .add("message",Objects.toString(reason,"Sprawdź ofertę.")).add("count",0).add("groups",Json.createArrayBuilder()).build();
      }
      rows.add(row);
      progress++;
    }
    flags+=missing.size();
    boolean repeat=old.getBoolean("repeat") && (old.getInt("days")>0 || today.isBefore(range[1]));
    var next=repeat?today.plusDays(1).atTime(4,0).atZone(WARSAW).toInstant():null;
    var state=preview?"READY":flags>0?"REVIEW":"DONE";
    var history=Json.createArrayBuilder();
    var prior=old.getJsonArray("history");
    if (prior!=null) prior.stream().skip(Math.max(0,prior.size()-29)).forEach(history::add);
    history.add(Json.createObjectBuilder().add("at",Instant.now().toString()).add("action",job.action())
        .add("created",written).add("enabled",activated).add("review",flags));
    var data=Json.createObjectBuilder(old).add("events",rows).add("history",history).add("repeat",repeat)
        .add("from",start.toString()).add("to",range[1].toString()).add("review",flags)
        .add("missing",missing.size()).add("unassigned",result.unassigned()).add("other",result.otherVenues())
        .add("empty",result.noDates()).add("inactive",result.unavailable()).add("lastDate",result.lastDate())
        .add("created",written).add("enabled",activated).add("progress",progress)
        .add("next",next==null?"":next.toString()).build();
    jobs.save(job,state,job.action(),data,next);
  }
}
