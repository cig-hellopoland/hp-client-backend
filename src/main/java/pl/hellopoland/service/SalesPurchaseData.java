package pl.hellopoland.service;

import jakarta.ejb.Stateless;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import pl.hellopoland.bo.Order;
import pl.hellopoland.rest.dto.SalesPurchaseFields;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

/** Internal metadata lookup. Callers supply only order IDs within their already-authorized report scope. */
@Stateless
public class SalesPurchaseData {
  @PersistenceContext EntityManager em;

  public record Details(UUID purchaseId, Instant createdAt, Integer totalMinor, String state,
      Integer paidMinor, Instant paidAt, boolean paymentAccepted, boolean externalCheckout, Integer partTotalMinor) {}

  public Map<Long,Details> details(Collection<Long> orderIds) {
    var ids = orderIds.stream().filter(Objects::nonNull).distinct().toList();
    var result = new HashMap<Long,Details>();
    for (int offset = 0; offset < ids.size(); offset += 500) {
      @SuppressWarnings("unchecked") List<Object[]> rows = em.createNativeQuery("""
          select o.id,p.id,p.created_at,p.total_minor,p.state,
            case when o.purchase_id is not null then p.paid_minor else c.paid_minor end,
            case when o.purchase_id is not null then p.paid_at else c.paid_at end,
            coalesce(p.payment_accepted,false),c.order_id is not null,part.total_minor
          from orders o
          left join shared_purchase p on p.id=o.purchase_id
          left join external_ticket_checkout c on c.order_id=o.id
          left join shared_purchase_part part on part.order_id=o.id and part.purchase_id=o.purchase_id
          where o.id in (:ids)
          """).setParameter("ids",ids.subList(offset,Math.min(offset+500,ids.size()))).getResultList();
      for (var row : rows) result.put(((Number)row[0]).longValue(),new Details(
          row[1] == null ? null : UUID.fromString(row[1].toString()),instant(row[2]),number(row[3]),
          (String)row[4],number(row[5]),instant(row[6]),Boolean.TRUE.equals(row[7]),Boolean.TRUE.equals(row[8]),number(row[9])));
    }
    return result;
  }

  static SalesPurchaseFields fields(Order order, Details data, Integer orderTotal, boolean fullScope) {
    var fields = new SalesPurchaseFields();
    UUID parent = order.getPurchaseId();
    fields.purchaseType = parent == null ? "LEGACY" : "SHARED";
    // This digest groups visible parts without disclosing the public status capability of a mixed purchase.
    fields.purchaseKey = parent == null ? "order:" + (order.getId() == null ? order.getHash() : order.getId())
        : "purchase:" + digest(parent.toString());
    fields.paymentScope = fullScope ? "FULL" : "SCOPED";
    if (!fullScope) { fields.paymentState = "SCOPED"; return fields; }
    if (parent != null) {
      fields.purchaseHash = parent.toString();
      if (data == null || !parent.equals(data.purchaseId()) || data.partTotalMinor() == null) {
        fields.paymentScope = "MISSING"; fields.paymentState = "UNKNOWN"; return fields;
      }
      fields.purchaseState = data.state(); fields.purchaseTotalMinor = data.totalMinor();
      fields.purchasePaidMinor = data.paidMinor() == null && data.paidAt() == null ? 0 : data.paidMinor();
      fields.purchasePaidAt = data.paidAt() == null ? null : Date.from(data.paidAt());
      fields.paymentState = data.paymentAccepted() ? Integer.valueOf(0).equals(data.totalMinor()) ? "FREE" : "ACCEPTED"
          : data.paidAt() != null ? "REVIEW" : "UNPAID";
    } else {
      fields.purchaseState = order.getStatus() == null ? null : order.getStatus().name();
      fields.purchaseTotalMinor = orderTotal;
      if (data != null && data.externalCheckout()) {
        fields.purchasePaidMinor = data.paidMinor() == null && data.paidAt() == null ? 0 : data.paidMinor();
        fields.purchasePaidAt = data.paidAt() == null ? null : Date.from(data.paidAt());
        fields.paymentState = data.paidAt() == null ? "UNPAID" : Objects.equals(data.paidMinor(),orderTotal) ? "RECORDED" : "REVIEW";
      } else if (Integer.valueOf(0).equals(orderTotal) && order.getStatus() == Order.Status.CONFIRMED) {
        fields.purchasePaidMinor = 0; fields.paymentState = "FREE";
      } else {
        // Confirmed is not evidence of an actual amount received: legacy HT also permits operator confirmation.
        fields.paymentState = "LEGACY_UNKNOWN"; fields.paymentScope = "LEGACY_UNKNOWN";
      }
    }
    return fields;
  }

  static void copy(SalesPurchaseFields target,SalesPurchaseFields source) {
    target.purchaseKey=source.purchaseKey; target.purchaseType=source.purchaseType;
    target.purchaseHash=source.purchaseHash; target.purchaseState=source.purchaseState;
    target.purchaseTotalMinor=source.purchaseTotalMinor; target.purchasePaidMinor=source.purchasePaidMinor;
    target.purchasePaidAt=source.purchasePaidAt; target.paymentState=source.paymentState; target.paymentScope=source.paymentScope;
  }
  private static String digest(String value) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
    catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
  }
  private static Integer number(Object value) { return value == null ? null : Math.toIntExact(((Number)value).longValue()); }
  private static Instant instant(Object value) {
    if (value == null) return null;
    if (value instanceof Instant instant) return instant;
    if (value instanceof java.util.Date date) return date.toInstant();
    return ((java.time.OffsetDateTime)value).toInstant();
  }
}
