package pl.hellopoland.service;

import jakarta.persistence.EntityManager;
import pl.hellopoland.exception.conflict.ConflictingException;
import java.util.List;
import java.util.Objects;

/** Exact matches only. Neither ticket URLs nor order hashes are returned to the dashboard. */
public final class TicketCopyLookup {
  private TicketCopyLookup() {}

  public static class Request {
    public String reference;
    public String orderId;
  }

  public static class Result {
    public String orderId;
    public String provider;
    public boolean available;
  }

  record Match(String orderId, String hash, String purchase, String provider, boolean available,
               boolean specific) {
    Result preview() {
      Result row = new Result();
      row.orderId = orderId;
      row.provider = provider;
      row.available = available;
      return row;
    }
  }

  // Shared TPay data can be repeated on every child. Join to the parent once per order.
  static final String SQL = """
      with input as (select cast(:ref as text) as ref, cast(:number as bigint) as num)
      select o.id, o.hash, cast(p.id as text), coalesce(o.ticket_provider_code,'HELLOTICKET'),
             o.status='CONFIRMED' and
              (coalesce(o.ticket_provider_code,'HELLOTICKET')='HELLOTICKET'
               or (c.state='ISSUED' and c.provider_code=o.ticket_provider_code and exists (
                 select 1 from external_issued_ticket t where t.order_id=o.id
                   and t.provider_code=c.provider_code and t.environment=c.environment
                   and t.provider_status='sold' and length(trim(t.access_code))>0))),
             hit.specific
        from orders o cross join input i
        left join shared_purchase p on p.id=o.purchase_id
        left join external_ticket_checkout c on c.order_id=o.id
        cross join lateral (
          select o.id=i.num or lower(o.hash)=lower(i.ref)
             or (c.provider_code=o.ticket_provider_code and
                  (c.provider_order_ref=i.ref or
                   (i.ref ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
                    and lower(c.provider_order_ref)=lower(i.ref)))) as specific
        ) hit
       where hit.specific or cast(p.id as text)=lower(i.ref)
          or i.ref in (o.tpaypaymentid,o.tpaypaymentstatement,p.payment_id,p.payment_statement)
       order by o.id
      """;

  static String reference(Request input) {
    String value = input == null || input.reference == null ? "" : input.reference.strip();
    if (value.isBlank() || value.length() > 255 || value.chars().anyMatch(Character::isISOControl)) {
      throw new ConflictingException("Podaj numer zamówienia HP, numer transakcji TPay, ID zakupu HP lub ID zamówienia dostawcy.");
    }
    return value;
  }

  static long number(String ref) {
    if (ref.matches("[0-9]{1,19}")) {
      try { return Long.parseLong(ref); }
      catch (NumberFormatException ignored) { /* Long numeric TPay reference */ }
    }
    return -1L;
  }

  @SuppressWarnings("unchecked")
  static List<Match> find(EntityManager em, Request input) {
    String ref = reference(input);
    List<Object[]> rows = em.createNativeQuery(SQL).setParameter("ref", ref)
        .setParameter("number", number(ref)).getResultList();
    return matches(rows);
  }

  static List<Match> matches(List<Object[]> rows) {
    var found = rows.stream().map(r -> new Match(r[0].toString(), (String) r[1], (String) r[2],
        (String) r[3], Boolean.TRUE.equals(r[4]), Boolean.TRUE.equals(r[5]))).toList();
    if (found.isEmpty()) throw new ConflictingException("Nie znaleziono zamówienia. Sprawdź wpisany numer.");
    String parent = found.get(0).purchase();
    if (found.size() > 1 && (parent == null || found.stream().anyMatch(
        m -> m.specific() || !parent.equals(m.purchase())))) {
      throw new ConflictingException("Numer pasuje do różnych zamówień. Użyj innego identyfikatora lub wybierz wiersz w Ostatniej sprzedaży.");
    }
    return found;
  }

  static String selectedHash(List<Match> found, String orderId) {
    return found.stream().filter(m -> Objects.equals(m.orderId(), orderId) && m.available())
        .map(Match::hash).findFirst().orElseThrow(() ->
            new ConflictingException("Nie można wysłać tych biletów. Wyszukaj zamówienie ponownie."));
  }
}
