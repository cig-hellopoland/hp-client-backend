package pl.hellopoland.externaltickets;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import pl.hellopoland.exception.conflict.ConflictingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.*;

/** Suggestions require an operator decision; they never merge or change a record's supplier. */
@Stateless
@RolesAllowed({"root", "admin"})
public class ExternalCatalogConflicts {
  @PersistenceContext EntityManager em;

  public record Candidate(long id, String name, String detail, boolean selectable, String reason) {}
  public record Review(List<Candidate> candidates, String reviewToken, Long linkedId, boolean more) {}

  // Shared by Biledo import transactions, including imports with different source UUIDs.
  static void lockImports(EntityManager em) {
    em.createNativeQuery("select 1 from pg_advisory_xact_lock(72841069421)").getSingleResult();
  }

  public Review partners(String provider, String env, String ref, String name, String email, String search) {
    var linked = linked("select partner_id from external_partner_link where provider_code=:provider and environment=:env and partner_ref=:ref",
        provider, env, ref);
    var source = partnerRows(name, email, "", linked);
    var rows = blank(search) ? source : partnerRows(name, email, search, linked);
    var candidates = rows.stream().map(row -> new Candidate(number(row[0]), string(row[1]),
        join(string(row[2]), string(row[3]) == null ? null : "NIP " + row[3], string(row[4]), string(row[5])),
        !Boolean.TRUE.equals(row[6]), Boolean.TRUE.equals(row[6]) ? "Partner jest zablokowany." : null)).toList();
    return review(candidates, source, linked, provider, env, "partner", ref, name, email);
  }

  public Review venues(String provider, String env, String partnerRef, String venueRef,
      String name, String city, String street, String search) {
    Long partnerId = linked("select partner_id from external_partner_link where provider_code=:provider and environment=:env and partner_ref=:ref",
        provider, env, partnerRef);
    if (partnerId == null) throw new ConflictingException("Najpierw powiąż partnera HP.");
    var rows = em.createNativeQuery("""
        select sight_id from external_venue_link where provider_code=:provider and environment=:env
          and partner_ref=:partner and venue_ref=:venue
        """).setParameter("provider", provider).setParameter("env", env).setParameter("partner", partnerRef)
        .setParameter("venue", venueRef).getResultList();
    Long linked = rows.isEmpty() ? null : ((Number) rows.getFirst()).longValue();
    var source = venueRows(partnerId, name, city, street, "", linked);
    if (linked != null && source.stream().noneMatch(row -> number(row[0]) == linked.longValue())) {
      throw new ConflictingException("Zapisane powiązanie obiektu jest niezgodne z partnerem HP. Wyjaśnij powiązanie przed importem.");
    }
    var found = blank(search) ? source : venueRows(partnerId, name, city, street, search, linked);
    var candidates = found.stream().map(row -> {
      boolean own = row[4] != null && partnerId.equals(number(row[4]));
      boolean active = Boolean.TRUE.equals(row[6]) && !Boolean.TRUE.equals(row[7]);
      return new Candidate(number(row[0]), string(row[1]), join(string(row[2]), string(row[3]), "Partner: " + row[5]),
          own && active, !own ? "Obiekt należy do innego partnera HP." : !active ? "Obiekt jest nieaktywny lub zablokowany." : null);
    }).toList();
    return review(candidates, source, linked, provider, env, "venue", partnerRef, venueRef, name, city, street);
  }

  public Review offers(long sightId, String name, ExternalTicketSelection selection, String search) {
    var source = offerRows(sightId, name, selection, "");
    var rows = blank(search) ? source : offerRows(sightId, name, selection, search);
    var candidates = rows.stream().map(row -> {
      boolean provider = selection.providerCode.equals(row[2]);
      boolean active = Boolean.TRUE.equals(row[3]) && !Boolean.TRUE.equals(row[4]);
      boolean compatible = Boolean.TRUE.equals(row[6]);
      String reason = !provider ? "Oferta ma innego dostawcę; nie można zmienić jej źródła przez import."
          : !active ? "Oferta jest nieaktywna lub zablokowana."
          : !compatible ? "Oferta jest już powiązana z innym wydarzeniem, miejscem lub środowiskiem." : null;
      return new Candidate(number(row[0]), string(row[1]), join("Dostawca: " + Objects.toString(row[2], "brak"),
          Boolean.TRUE.equals(row[5]) ? "Opublikowana" : "Nieopublikowana"), reason == null, reason);
    }).toList();
    Long linked = source.stream().filter(row -> Boolean.TRUE.equals(row[7])).map(row -> number(row[0])).findFirst().orElse(null);
    return review(candidates, source, linked, selection.providerCode, selection.environment, "offer", sightId,
        selection.partnerRef, selection.eventRef, selection.venueRef, name);
  }

  public void requireReviewed(Review current, String token) {
    if (token == null || !MessageDigest.isEqual(current.reviewToken().getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
      throw new ConflictingException("Sprawdź możliwe duplikaty i ponownie potwierdź utworzenie nowego rekordu. Lista mogła się zmienić.");
    }
  }

  @SuppressWarnings("unchecked")
  private List<Object[]> partnerRows(String name, String email, String search, Long linked) {
    String n = norm("p.name"), e = norm("p.email"), tax = norm("p.taxnumber");
    return em.createNativeQuery("select p.id,p.name,p.email,p.taxnumber,a.city,a.street,p.blocked from partner p left join address a on a.id=p.address_id where "
        + match(n, "name") + " or (:email<>'' and " + e + "=:email) or " + search("query", n, e, tax)
        + " or p.id=:linked order by (p.id=:linked) desc," + search("query", n, e, tax) + " desc,p.id desc")
        .setParameter("name", normalize(name)).setParameter("namePattern", pattern(name))
        .setParameter("email", normalize(email)).setParameter("query", normalize(search)).setParameter("queryPattern", pattern(search))
        .setParameter("linked", linked == null ? -1L : linked).setMaxResults(51).getResultList();
  }

  @SuppressWarnings("unchecked")
  private List<Object[]> venueRows(long partnerId, String name, String city, String street, String search, Long linked) {
    String n = norm("s.name"), c = norm("s.city"), st = norm("s.street");
    return em.createNativeQuery("select s.id,s.name,s.city,s.street,s.partner_id,p.name,s.active,s.blocked from sight s left join partner p on p.id=s.partner_id where s.partner_id=:owner and ("
        + match(n, "name") + " or (:city<>'' and :street<>'' and " + c + "=:city and " + st + "=:street) or "
        + search("query", n, c, st) + " or s.id=:linked) order by (s.id=:linked) desc," + search("query", n, c, st) + " desc,s.id desc")
        .setParameter("owner", partnerId)
        .setParameter("name", normalize(name)).setParameter("namePattern", pattern(name))
        .setParameter("city", normalize(city)).setParameter("street", normalize(street))
        .setParameter("query", normalize(search)).setParameter("queryPattern", pattern(search))
        .setParameter("linked", linked == null ? -1L : linked).setMaxResults(51).getResultList();
  }

  @SuppressWarnings("unchecked")
  private List<Object[]> offerRows(long sightId, String name, ExternalTicketSelection selection, String search) {
    String same = "o.provider_code=:provider and o.environment=:env and o.partner_ref=:partner and o.event_ref=:event and coalesce(o.venue_ref,'')=:venue";
    String linked = "(exists(select 1 from external_ticket_option o where o.offer_id=e.id and " + same + ")"
        + " or exists(select 1 from external_offer_link o where o.offer_id=e.id and " + same + "))";
    String compatible = "(not exists(select 1 from external_ticket_option o where o.offer_id=e.id and not (" + same + "))"
        + " and not exists(select 1 from external_offer_link o where o.offer_id=e.id and not (" + same + ")))";
    return em.createNativeQuery("select e.id,e.name,e.ticket_provider_code,e.active,e.blocked,e.published," + compatible + "," + linked
        + " from sightevent e where e.sight_id=:sight and (" + match(norm("e.name"), "name") + " or "
        + search("query", norm("e.name")) + " or " + linked + ") order by " + linked + " desc,"
        + search("query", norm("e.name")) + " desc,e.id desc")
        .setParameter("sight", sightId).setParameter("name", normalize(name)).setParameter("namePattern", pattern(name))
        .setParameter("query", normalize(search)).setParameter("queryPattern", pattern(search))
        .setParameter("provider", selection.providerCode).setParameter("env", selection.environment)
        .setParameter("partner", selection.partnerRef).setParameter("event", selection.eventRef)
        .setParameter("venue", Objects.toString(selection.venueRef, "")).setMaxResults(51).getResultList();
  }

  private Long linked(String sql, String provider, String env, String ref) {
    var values = em.createNativeQuery(sql).setParameter("provider", provider).setParameter("env", env)
        .setParameter("ref", ref).getResultList();
    return values.isEmpty() ? null : ((Number) values.getFirst()).longValue();
  }

  private Review review(List<Candidate> candidates, List<Object[]> source, Long linked, Object... identity) {
    try {
      // Source suggestions, including their state, are rechecked in the write transaction. Manual searches do not change the acknowledgement.
      String content = Arrays.deepToString(identity) + Arrays.deepToString(source.toArray());
      String token = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
      return new Review(candidates.stream().limit(50).toList(), token, linked, candidates.size() > 50);
    } catch (java.security.NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
  }

  static String normalize(String value) {
    return Normalizer.normalize(Objects.toString(value, "").toLowerCase(Locale.ROOT).replace('ł', 'l'), Normalizer.Form.NFD)
        .replaceAll("\\p{M}+", "").replaceAll("[^a-z0-9]", "");
  }
  private static String norm(String field) {
    return "regexp_replace(lower(translate(coalesce(" + field
        + ",''),'ĄĆĘŁŃÓŚŹŻąćęłńóśźż','ACELNOSZZacelnoszz')),'[^a-z0-9]','','g')";
  }
  private static String pattern(String value) { String n = normalize(value); return n.length() < 3 ? n : "%" + n + "%"; }
  private static String match(String expression, String parameter) {
    return "(:" + parameter + "<>'' and (" + expression + "=:" + parameter + " or " + expression + " like :" + parameter + "Pattern))";
  }
  private static String search(String parameter, String... columns) {
    return "(" + String.join(" or ", Arrays.stream(columns).map(column -> match(column, parameter)).toList()) + ")";
  }
  private static long number(Object value) { return ((Number) value).longValue(); }
  private static String string(Object value) { return value == null ? null : value.toString(); }
  private static String join(String... values) { return String.join(" · ", Arrays.stream(values).filter(value -> value != null && !value.isBlank()).toList()); }
  private static boolean blank(String value) { return value == null || value.isBlank(); }
}
