package pl.hellopoland.externaltickets;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.json.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.*;

/** Saved HP bindings for the current supplier catalog page, never name-based guesses. */
@Stateless
@RolesAllowed({"root", "admin"})
public class ExternalCatalogStatus {
  @PersistenceContext EntityManager em;

  public JsonObject annotate(JsonObject page, String kind, String provider, String environment, String partner) {
    var items = page.getJsonArray("items").getValuesAs(JsonObject.class);
    if (items.isEmpty()) return page;
    var refs = items.stream().map(item -> item.getString("uuid")).distinct().toList();
    String sql = switch (kind) {
      case "partners" -> """
          select l.partner_ref,l.partner_id,p.name,'',
            (p.id is not null and not coalesce(p.blocked,false))
          from external_partner_link l left join partner p on p.id=l.partner_id
          where l.provider_code=:provider and l.environment=:env and l.partner_ref in (:refs)
          """;
      case "venues" -> """
          select l.venue_ref,l.sight_id,s.name,l.venue_ref,
            (s.id is not null and s.active and not coalesce(s.blocked,false)
              and p.id is not null and not coalesce(p.blocked,false) and s.partner_id=p.id)
          from external_venue_link l left join sight s on s.id=l.sight_id
          left join external_partner_link pl on pl.provider_code=l.provider_code
            and pl.environment=l.environment and pl.partner_ref=l.partner_ref
          left join partner p on p.id=pl.partner_id
          where l.provider_code=:provider and l.environment=:env and l.partner_ref=:partner
            and l.venue_ref in (:refs)
          """;
      case "offers" -> """
          select l.event_ref,l.offer_id,e.name,l.venue_ref,
            (e.id is not null and e.active and not coalesce(e.blocked,false)
              and e.ticket_provider_code=:provider and s.active and not coalesce(s.blocked,false)
              and p.id is not null and not coalesce(p.blocked,false) and s.partner_id=p.id
              and vl.sight_id=s.id)
          from (
            select provider_code,environment,partner_ref,event_ref,venue_ref,offer_id from external_offer_link
            union
            select provider_code,environment,partner_ref,event_ref,coalesce(venue_ref,''),offer_id from external_ticket_option
          ) l
          left join sightevent e on e.id=l.offer_id left join sight s on s.id=e.sight_id
          left join external_partner_link pl on pl.provider_code=l.provider_code
            and pl.environment=l.environment and pl.partner_ref=l.partner_ref
          left join partner p on p.id=pl.partner_id
          left join external_venue_link vl on vl.provider_code=l.provider_code
            and vl.environment=l.environment and vl.partner_ref=l.partner_ref and vl.venue_ref=l.venue_ref
          where l.provider_code=:provider and l.environment=:env and l.partner_ref=:partner
            and l.event_ref in (:refs)
          """;
      default -> throw new IllegalArgumentException("Unknown supplier catalog kind");
    };
    var query = em.createNativeQuery(sql).setParameter("provider", provider)
        .setParameter("env", environment).setParameter("refs", refs);
    if (!"partners".equals(kind)) query.setParameter("partner", partner);
    @SuppressWarnings("unchecked") List<Object[]> rows = query.getResultList();
    var result = Json.createArrayBuilder();
    for (var item : items) {
      var links = rows.stream().filter(row -> item.getString("uuid").equals(row[0]))
          .sorted(Comparator.comparingLong(row -> ((Number) row[1]).longValue())).toList();
      var bindings = Json.createArrayBuilder();
      for (var row : links) {
        String venue = Objects.toString(row[3], "");
        boolean ambiguous = links.stream().filter(other -> venue.equals(Objects.toString(other[3], "")))
            .map(other -> ((Number) other[1]).longValue()).distinct().count() > 1;
        bindings.add(Json.createObjectBuilder().add("id", ((Number) row[1]).longValue())
            .add("name", Objects.toString(row[2], "Brak rekordu HP"))
            .add("venueRef", venue).add("requiresReview", ambiguous || !Boolean.TRUE.equals(row[4])));
      }
      result.add(Json.createObjectBuilder(item).add("hpLinks", bindings));
    }
    return Json.createObjectBuilder(page).add("items", result).build();
  }
}
