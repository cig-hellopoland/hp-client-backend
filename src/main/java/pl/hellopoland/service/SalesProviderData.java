package pl.hellopoland.service;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.math.BigDecimal;
import java.util.*;

/** Read only purchase snapshots, bounded to entries already allowed by the sales report. */
@Stateless
@RolesAllowed({"root", "admin", "salesman", "helpdesk_partner_manager",
    "helpdesk_content_manager", "helpdesk_support"})
public class SalesProviderData {
  @PersistenceContext EntityManager em;

  public record Provider(String code, String displayName) {}
  public record Details(String code, String environment, String orderRef, String state,
      BigDecimal cost, int issued, int cancelled, int refunded, int refundedMinor) {}

  public List<Provider> providers() {
    @SuppressWarnings("unchecked") List<Object[]> rows = em.createNativeQuery(
        "select code,display_name from ticket_provider order by display_name,code").getResultList();
    return rows.stream().map(row -> new Provider((String) row[0], (String) row[1])).toList();
  }

  public Map<Long, Details> details(Collection<Long> entryIds) {
    var ids = entryIds.stream().filter(Objects::nonNull).distinct().toList();
    var result = new HashMap<Long, Details>();
    for (int offset = 0; offset < ids.size(); offset += 500) {
      @SuppressWarnings("unchecked") List<Object[]> rows = em.createNativeQuery("""
          select c.order_entry_id,c.provider_code,c.environment,c.provider_order_ref,c.state,c.provider_total,
            counts.issued,counts.cancelled,counts.refunded,counts.refunded_minor
          from external_ticket_checkout c
          left join lateral (
            select count(t.ticket_ref) issued,
              count(t.ticket_ref) filter(where t.provider_status='refund_confirmed') cancelled,
              count(t.ticket_ref) filter(where r.state='REFUNDED') refunded,
              coalesce(sum(r.amount_minor) filter(where r.state='REFUNDED'),0) refunded_minor
            from external_issued_ticket t
            left join external_ticket_refund r on r.provider_code=t.provider_code
              and r.environment=t.environment and r.ticket_ref=t.ticket_ref and r.order_id=t.order_id
            where t.order_id=c.order_id and t.provider_code=c.provider_code and t.environment=c.environment
          ) counts on true
          where c.order_entry_id in (:ids)
          """).setParameter("ids", ids.subList(offset, Math.min(offset + 500, ids.size()))).getResultList();
      for (var row : rows) result.put(((Number) row[0]).longValue(), new Details((String) row[1],
          (String) row[2], (String) row[3], (String) row[4], (BigDecimal) row[5],
          integer(row[6]), integer(row[7]), integer(row[8]), integer(row[9])));
    }
    return result;
  }

  private static int integer(Object value) { return Math.toIntExact(((Number) value).longValue()); }
}
