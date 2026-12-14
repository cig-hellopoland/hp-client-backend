package pl.hellopoland.externaltickets;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import jakarta.json.*;
import jakarta.persistence.*;
import pl.hellopoland.biledo.BiledoPeriodCatalog.*;
import pl.hellopoland.bo.SightEvent;
import pl.hellopoland.exception.conflict.ConflictingException;
import java.time.*;
import java.util.*;

import static pl.hellopoland.biledo.BiledoPeriodCatalog.day;

/** One transaction per event. Supplier requests have all completed before this boundary. */
@Stateless
@RolesAllowed({"root","admin"})
public class PeriodOffers {
  @PersistenceContext EntityManager em;
  @Inject ExternalCatalogLinks links;
  @Inject ExternalCatalogConflicts conflicts;
  @Inject ExternalOfferCatalog catalog;

  static String key(ExternalTicketSelection s) {
    return s.termRef()+"|"+s.variantRef()+"|"+(s.numbered()?"N:"+s.placeGroupRef():"P:"+s.placeRef());
  }

  static boolean changed(ExternalTicketOption old, Line line) {
    var before=old.selection;
    var now=line.selection();
    return !Objects.equals(before.entryAt(),now.entryAt())
        || !Objects.equals(before.placeGroupRef(),now.placeGroupRef())
        || before.capacityLimited()!=now.capacityLimited()
        || old.periodRule!=null && !old.periodRule.equals(line.rule());
  }

  static JsonObject summary(Event event, List<Line> lines, Map<String,ExternalTicketOption> known,
                            ExternalCatalogConflicts.Review match) {
    var counts=new LinkedHashMap<String,Integer>();
    var fresh=new HashMap<String,Integer>();
    var first=new LinkedHashMap<String,Line>();
    var days=new TreeMap<String,Set<String>>();
    int kept=0, changes=0;
    for (var line:lines) {
      var s=line.selection();
      days.computeIfAbsent(day(s.entryAt()).toString(),k->new HashSet<>()).add(s.termRef());
      var old=known.get(key(s));
      if (old!=null) {
        kept++;
        if (changed(old,line)) changes++;
      } else fresh.merge(line.rule(),1,Integer::sum);
      counts.merge(line.rule(),1,Integer::sum);
      first.putIfAbsent(line.rule(),line);
    }
    var groups=Json.createArrayBuilder();
    first.forEach((rule,line)->groups.add(Json.createObjectBuilder().add("key",rule)
        .add("name",line.name()).add("group",line.group()).add("cost",line.cost()).add("list",line.priceList())
        .add("suggested",line.suggested()).add("count",counts.get(rule)).add("fresh",fresh.getOrDefault(rule,0))));
    var dates=Json.createObjectBuilder();
    days.forEach((d,refs)->dates.add(d,refs.size()));
    boolean conflict=match.linkedId()==null && (!match.candidates().isEmpty() || match.more());
    boolean blocked=match.linkedId()!=null && match.candidates().stream()
        .noneMatch(c->c.id()==match.linkedId() && c.selectable());
    var similar=Json.createArrayBuilder();
    if (conflict || blocked) match.candidates().forEach(c->similar.add(Json.createObjectBuilder()
        .add("id",c.id()).add("name",c.name()).add("detail",Objects.toString(c.detail(),""))
        .add("reason",Objects.toString(c.reason(),""))));
    return Json.createObjectBuilder().add("event",event.ref()).add("name",event.name())
        .add("similar",similar)
        .add("offerId",match.linkedId()==null ? 0L : match.linkedId()).add("token",match.reviewToken())
        .add("conflict",conflict).add("blocked",blocked).add("kept",kept).add("changed",changes)
        .add("dates",dates).add("groups",groups).add("errors",event.errors())
        .add("noPrices",event.datesWithoutPrices()).add("count",lines.size()).build();
  }

  public JsonObject process(PeriodJobs.Job job, Event event, JsonObject decision, boolean activate) {
    var target=job.target();
    if (decision!=null) {
      // A stale timer or a second instance must never commit a superseded job.
      PeriodJobs.lockLease(em,job);
      ExternalCatalogConflicts.lockImports(em);
    }
    links.requireLinkedTarget("BILEDO",target.environment(),target.partner(),target.venue(),target.sight());
    var source=new ExternalTicketSelection("BILEDO",target.environment(),target.partner(),event.ref(),
        target.venue(),null,null,null,null);
    var match=conflicts.offers(target.sight(),event.name(),source,null);
    var known=new HashMap<String,ExternalTicketOption>();
    if (match.linkedId()!=null) {
      if (decision!=null) em.find(SightEvent.class,match.linkedId(),LockModeType.PESSIMISTIC_WRITE);
      var query=em.createQuery("select o from ExternalTicketOption o where o.offerId=:id",ExternalTicketOption.class)
          .setParameter("id",match.linkedId());
      if (decision!=null) query.setLockMode(LockModeType.PESSIMISTIC_WRITE);
      for (var old:query.getResultList()) {
        var s=old.selection;
        if (!"BILEDO".equals(s.providerCode()) || !target.environment().equals(s.environment())
            || !target.partner().equals(s.partnerRef()) || !event.ref().equals(s.eventRef())
            || !target.venue().equals(s.venueRef()) || known.put(key(s),old)!=null)
          throw new ConflictingException("Niejednoznaczne powiązanie lub podwójny wariant.");
      }
    }
    var lines=new LinkedHashMap<String,Line>();
    for (var line:event.lines()) {
      var s=line.selection();
      if (!target.venue().equals(s.venueRef()) || !target.partner().equals(s.partnerRef())
          || !event.ref().equals(s.eventRef()) || !target.environment().equals(s.environment())
          || !"BILEDO".equals(s.providerCode())) throw new ConflictingException("Niezgodne źródło.");
      if (decision!=null && decision.getJsonArray("exclude").contains(Json.createValue(day(s.entryAt()).toString()))) continue;
      if (lines.put(key(s),line)!=null) throw new ConflictingException("Powtórzony wariant.");
    }
    var row=summary(event,List.copyOf(lines.values()),known,match);
    if (decision==null || row.getBoolean("blocked") || lines.isEmpty()) return row;
    var prices=decision.getJsonObject("prices");
    long accepted=decision.getJsonNumber("offerId").longValueExact();
    if (accepted!=0 && !Objects.equals(match.linkedId(),accepted))
      throw new ConflictingException("Powiązanie oferty uległo zmianie.");
    if (accepted==0 && match.linkedId()!=null && known.values().stream().noneMatch(o->job.id().equals(o.periodImportId)))
      throw new ConflictingException("Inny import powiązał ofertę. Odśwież podgląd.");
    if (match.linkedId()==null) conflicts.requireReviewed(match,decision.getString("token"));
    int created=0, enabled=0, pending=0, active=0;
    Long offerId=match.linkedId();
    var now=Instant.now();
    for (var line:lines.values()) {
      var old=known.get(key(line.selection()));
      if (!line.selection().entryAt().isAfter(now)) continue;
      if (old!=null && changed(old,line)) {
        // Never sell an imported tariff whose source conditions have changed.
        if (old.periodRule!=null) { old.enabled=false; old.syncStatus="REVIEW"; old.syncedAt=null; }
        continue;
      }
      if (!prices.containsKey(line.rule())) { if (old==null) pending++; continue; }
      int price=prices.getJsonNumber(line.rule()).intValueExact();
      if (price<=0) throw new ConflictingException("Brak ceny detalicznej.");
      if (old!=null) {
        if (activate && job.id().equals(old.periodImportId) && !old.enabled && old.retailPriceMinor==price) {
          old.enabled=true; old.syncedAt=null; old.syncStatus=null; enabled++;
        }
        if (job.id().equals(old.periodImportId) && old.enabled) active++;
        continue;
      }
      if ("ENABLE".equals(job.action())) { pending++; continue; }
      if (created==0) {
        offerId=catalog.ensure(target.sight(),offerId,event.name(),source,event.description(),decision.getString("token")).offerId();
      }
      var opt=new ExternalTicketOption();
      opt.id=UUID.randomUUID(); opt.offerId=offerId;
      opt.selection=line.selection().copy(); opt.ticketName=line.name();
      opt.retailPriceMinor=price; opt.periodImportId=job.id(); opt.periodRule=line.rule();
      opt.enabled=activate;
      if (activate) { enabled++; active++; }
      em.persist(opt);
      created++;
    }
    boolean canPublish=active>0 && accepted==0 && offerId!=null && !em.find(SightEvent.class,offerId).isPublished();
    return Json.createObjectBuilder(row).add("offerId",offerId==null?0L:offerId).add("canPublish",canPublish)
        .add("created",created).add("enabled",enabled).add("pending",pending).build();
  }
}
