package pl.hellopoland.externaltickets;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import jakarta.json.*;
import jakarta.persistence.*;
import pl.hellopoland.biledo.BiledoCatalogClient;
import pl.hellopoland.biledo.BiledoPeriodCatalog.Target;
import pl.hellopoland.exception.conflict.ConflictingException;
import java.io.StringReader;
import java.time.*;
import java.util.*;

import static pl.hellopoland.biledo.BiledoPeriodCatalog.WARSAW;

@Stateless
@RolesAllowed({"root","admin"})
public class PeriodJobs {
  @PersistenceContext EntityManager em;
  @Inject BiledoCatalogClient client;
  @Inject ExternalCatalogLinks links;

  public record Job(UUID id, Target target, String phase, String action, long revision, JsonObject data) {
    public JsonObject view() {
      var safe=Json.createObjectBuilder(data).remove("decisions");
      if ("RUNNING".equals(phase) || "QUEUED".equals(phase)) safe.remove("events").remove("history");
      return safe.add("id",id.toString()).add("phase",phase).add("action",action).add("revision",revision)
          .add("sight",target.sight()).add("partner",target.partner()).add("venue",target.venue()).build();
    }
  }

  static final String COLUMNS="id, environment, partner_ref, venue_ref, sight_id, phase, action, revision, data";
  static Job job(Object[] r) {
    var target=new Target((String)r[1],(String)r[2],(String)r[3],((Number)r[4]).longValue());
    try (var reader=Json.createReader(new StringReader((String)r[8]))) {
      return new Job(UUID.fromString(r[0].toString()),target,(String)r[5],(String)r[6],((Number)r[7]).longValue(),reader.readObject());
    }
  }

  static void check(boolean value, String message) {
    if (!value) throw new ConflictingException(message);
  }

  @SuppressWarnings("unchecked")
  public JsonObject index() {
    String env=client.environment();
    var targets=Json.createArrayBuilder();
    List<Object[]> rows=em.createNativeQuery("""
        select v.sight_id,s.name,p.name,v.partner_ref,v.venue_ref from external_venue_link v
        join external_partner_link l using(provider_code,environment,partner_ref)
        join sight s on s.id=v.sight_id and s.partner_id=l.partner_id
        join partner p on p.id=s.partner_id
        where v.environment=:env and v.provider_code='BILEDO' and s.active and not s.blocked and not p.blocked
        order by p.name,s.name,v.venue_ref
        """).setParameter("env",env).getResultList();
    for (var r:rows) targets.add(Json.createObjectBuilder().add("sight",((Number)r[0]).longValue())
        .add("name",String.valueOf(r[1])).add("partnerName",String.valueOf(r[2]))
        .add("partner",r[3].toString()).add("venue",r[4].toString()));
    var history=Json.createArrayBuilder();
    List<Object[]> jobs=em.createNativeQuery("""
        select id,sight_id,phase,created_at at time zone 'Europe/Warsaw',next_run is not null,
               partner_ref,venue_ref from biledo_period_import where environment=:env
        order by (next_run is not null or phase in ('RUNNING','QUEUED')) desc,created_at desc
        """).setParameter("env",env).setMaxResults(100).getResultList();
    for (var r:jobs) history.add(Json.createObjectBuilder().add("id",r[0].toString()).add("sight",((Number)r[1]).longValue())
        .add("phase",r[2].toString()).add("created",r[3].toString().substring(0,16))
        .add("scheduled",Boolean.TRUE.equals(r[4])).add("partner",r[5].toString()).add("venue",r[6].toString()));
    return Json.createObjectBuilder().add("environment",env).add("targets",targets).add("jobs",history)
        .add("today",LocalDate.now(WARSAW).toString()).build();
  }

  public Job get(UUID id, boolean lock) {
    var rows=em.createNativeQuery("select "+COLUMNS+" from biledo_period_import where id=:id and environment=:env"+(lock?" for update":""))
        .setParameter("id",id).setParameter("env",client.environment()).getResultList();
    check(rows.size()==1,"Brak zadania w aktualnym środowisku.");
    return job((Object[])rows.getFirst());
  }

  static LocalDate[] window(JsonObject data, LocalDate today) {
    LocalDate from=LocalDate.parse(data.getString("from"));
    LocalDate to=LocalDate.parse(data.getString("to"));
    int days=data.getInt("days",0);
    if (days!=0) {
      check(Set.of(30,90,180,365).contains(days),"Wybierz prawidłowy okres.");
      from=today;
      to=from.plusDays(days-1L);
    }
    check(!to.isBefore(from) && to.isBefore(from.plusYears(1)),"Zakres może obejmować najwyżej rok.");
    return new LocalDate[]{from,to};
  }

  public Job preview(JsonObject request) {
    return validated(()->previewRequest(request));
  }

  private Job validated(java.util.function.Supplier<Job> command) {
    try { return command.get(); }
    catch (IllegalArgumentException | DateTimeException | ArithmeticException | ClassCastException |
           NoSuchElementException | NullPointerException malformed) {
      throw new ConflictingException("Sprawdź obiekt, zakres dat, wybór ofert i ceny.");
    }
  }

  private Job previewRequest(JsonObject request) {
    Target t=new Target(client.environment(),UUID.fromString(request.getString("partner")).toString(),
        UUID.fromString(request.getString("venue")).toString(),request.getJsonNumber("sight").longValueExact());
    var today=LocalDate.now(WARSAW);
    var range=window(request,today);
    check(!range[0].isBefore(today),"Początek okresu jest w przeszłości.");
    ExternalCatalogConflicts.lockImports(em);
    links.requireLinkedTarget("BILEDO",t.environment(),t.partner(),t.venue(),t.sight());
    free(t);
    var data=Json.createObjectBuilder().add("from",range[0].toString()).add("to",range[1].toString())
        .add("days",request.getInt("days",0)).add("repeat",false).add("autoEnable",false).build();
    var id=UUID.randomUUID();
    em.createNativeQuery("""
        insert into biledo_period_import(id,environment,partner_ref,venue_ref,sight_id,phase,action,data)
        values(:id,:env,:partner,:venue,:sight,'QUEUED','PREVIEW',:data)
        """).setParameter("id",id).setParameter("env",t.environment()).setParameter("partner",t.partner())
        .setParameter("venue",t.venue()).setParameter("sight",t.sight()).setParameter("data",data.toString()).executeUpdate();
    return get(id,false);
  }

  private void free(Target t) {
    check(em.createNativeQuery("""
        select 1 from biledo_period_import where environment=:env and partner_ref=:partner and venue_ref=:venue
        and phase in ('QUEUED','RUNNING')
        """).setParameter("env",t.environment()).setParameter("partner",t.partner()).setParameter("venue",t.venue())
        .getResultList().isEmpty(),"Trwa już import tego obiektu. Otwórz go w historii.");
  }

  static JsonObject decisions(JsonArray events, JsonArray choices) {
    var approved=Json.createObjectBuilder();
    var seen=new HashSet<String>();
    for (JsonObject choice:choices.getValuesAs(JsonObject.class)) {
      String id=choice.getString("event");
      check(seen.add(id),"Powtórzona oferta.");
      var row=events.getValuesAs(JsonObject.class).stream().filter(e->e.getString("event").equals(id)).findFirst().orElseThrow();
      check(!row.getBoolean("blocked") && row.getInt("count")>0 &&
          (!row.getBoolean("conflict") || choice.getBoolean("confirm",false)),"Wyjaśnij konflikty i zaznacz dostępne oferty.");
      var prices=Json.createObjectBuilder();
      var input=choice.getJsonObject("prices");
      for (JsonObject group:row.getJsonArray("groups").getValuesAs(JsonObject.class)) {
        String key=group.getString("key");
        if (group.getInt("fresh")==0 && (input==null || !input.containsKey(key))) continue;
        check(input!=null && input.get(key) instanceof JsonNumber && input.getJsonNumber(key).intValueExact()>0,
            "Brak dodatniej ceny detalicznej.");
        prices.add(key,input.getJsonNumber(key).intValueExact());
      }
      var excluded=choice.getJsonArray("exclude");
      if (excluded==null) excluded=JsonValue.EMPTY_JSON_ARRAY;
      for (var date:excluded.getValuesAs(JsonString.class))
        check(row.getJsonObject("dates").containsKey(date.getString()),"Dzień poza podglądem.");
      check(excluded.size()<row.getJsonObject("dates").size(),"Wykluczono wszystkie dni.");
      approved.add(id,Json.createObjectBuilder().add("prices",prices).add("exclude",excluded)
          .add("token",row.getString("token")).add("offerId",row.getJsonNumber("offerId")));
    }
    check(!seen.isEmpty(),"Wybierz co najmniej jedną ofertę.");
    return approved.build();
  }

  public Job command(UUID id,String command,JsonObject request) {
    return validated(()->commandRequest(id,command,request));
  }

  private Job commandRequest(UUID id,String command,JsonObject request) {
    var previous=get(id,true);
    var t=previous.target();
    check(previous.revision()==request.getJsonNumber("revision").longValueExact()
        && !Set.of("QUEUED","RUNNING").contains(previous.phase()),"Odśwież stan zadania.");
    var old=previous.data();
    var data=Json.createObjectBuilder(old).remove("message");
    if ("STOP".equals(command)) {
      check(old.getBoolean("repeat",false),"Harmonogram jest już wyłączony.");
      save(previous,previous.phase(),previous.action(),data.add("repeat",false).add("autoEnable",false).add("next","").build(),null);
      return get(id,false);
    }
    ExternalCatalogConflicts.lockImports(em);
    links.requireLinkedTarget("BILEDO",t.environment(),t.partner(),t.venue(),t.sight());
    free(t);
    switch (command) {
      case "SAVE" -> {
        check("READY".equals(previous.phase()),"Wykonaj nowy podgląd.");
        boolean repeat=request.getBoolean("repeat",false);
        if (repeat) check(em.createNativeQuery("""
            select 1 from biledo_period_import where environment=:env and partner_ref=:p and venue_ref=:v and next_run is not null
            """).setParameter("env",t.environment()).setParameter("p",t.partner()).setParameter("v",t.venue())
            .getResultList().isEmpty(),"Wyłącz poprzedni harmonogram obiektu.");
        data.add("decisions",decisions(old.getJsonArray("events"),request.getJsonArray("offers"))).add("repeat",repeat);
      }
      case "ENABLE" -> {
        check(Set.of("DONE","REVIEW").contains(previous.phase()) && old.containsKey("decisions"),"Najpierw zapisz import.");
        data.add("autoEnable",old.getBoolean("repeat",false) && request.getBoolean("autoEnable",false));
      }
      case "RETRY" -> {
        check(Set.of("ERROR","REVIEW","DONE").contains(previous.phase()),"Nie można ponowić tego zadania.");
        command=old.containsKey("decisions") ? "REPEAT" : "PREVIEW";
      }
      default -> throw new ConflictingException("Nieznana operacja.");
    }
    var next=resetProgress(data.build()).build();
    save(previous,"QUEUED",command,next,next.getBoolean("repeat")?Instant.now().plusSeconds(86400):null);
    return get(id,false);
  }

  static JsonObjectBuilder resetProgress(JsonObject data) {
    return Json.createObjectBuilder(data).remove("message").remove("checkedTerms").remove("totalTerms")
        .remove("checkedAt").add("progress",0);
  }

  public Job claim(String env) {
    var rows=em.createNativeQuery("select "+COLUMNS+"""
         from biledo_period_import j where environment=:env and (
           phase='QUEUED' or (phase='RUNNING' and updated_at<now()-interval '10 minutes')
           or (phase not in ('QUEUED','RUNNING') and next_run<=now() and not exists
             (select 1 from biledo_period_import x where x.environment=j.environment and x.partner_ref=j.partner_ref
              and x.venue_ref=j.venue_ref and x.phase in ('QUEUED','RUNNING'))))
        order by updated_at for update skip locked limit 1
        """).setParameter("env",env).getResultList();
    if (rows.isEmpty()) return null;
    Job j=job((Object[])rows.getFirst());
    boolean scheduled=!Set.of("RUNNING","QUEUED").contains(j.phase());
    var data=resetProgress(j.data()).remove("events").build();
    save(j,"RUNNING",scheduled?"REPEAT":j.action(),data,data.getBoolean("repeat")?Instant.now().plusSeconds(86400):null);
    return get(j.id(),false);
  }

  static void lockLease(EntityManager em,Job j) {
    check(!em.createNativeQuery("select 1 from biledo_period_import where id=:id and phase='RUNNING' and revision=:rev for update")
        .setParameter("id",j.id()).setParameter("rev",j.revision()).getResultList().isEmpty(),"Zadanie przejęła inna instancja.");
  }

  public void pulse(Job j,int progress,int checked,int total) {
    var patch=Json.createObjectBuilder().add("progress",progress).add("checkedTerms",checked)
        .add("totalTerms",total).add("checkedAt",Instant.now().toString()).build();
    check(em.createNativeQuery("""
        update biledo_period_import set updated_at=now(), data=cast((cast(data as jsonb) || cast(:patch as jsonb)) as text)
        where id=:id and phase='RUNNING' and revision=:rev
        """).setParameter("patch",patch.toString()).setParameter("id",j.id()).setParameter("rev",j.revision()).executeUpdate()==1,
        "Zadanie przejęła inna instancja.");
  }

  public void save(Job job,String phase,String action,JsonObject data,Instant next) {
    check(em.createNativeQuery("""
        update biledo_period_import set phase=:phase,action=:action,data=:data,revision=revision+1,
            updated_at=now(), next_run=cast(nullif(:next,'') as timestamptz) where id=:id and revision=:rev
        """).setParameter("phase",phase).setParameter("action",action).setParameter("data",data.toString())
        .setParameter("next",next==null?"":next.toString())
        .setParameter("id",job.id()).setParameter("rev",job.revision()).executeUpdate()==1,"Zadanie zostało już zmienione.");
  }
}
