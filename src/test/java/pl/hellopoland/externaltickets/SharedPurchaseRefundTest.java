package pl.hellopoland.externaltickets;

import jakarta.persistence.*;
import org.junit.Test;
import pl.hellopoland.bo.Order;
import pl.hellopoland.purchases.Purchase;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.UUID;
import static org.junit.Assert.*;

public class SharedPurchaseRefundTest {
  @Test public void partsShareThePaymentButRefundRequestsAreSerializedAcrossTheParent() {
    var db = new Fixture(); db.busy = 1;
    assertNull(db.tx.claim(db.refund.id,null,false));
    assertFalse(db.refund.processing); assertTrue(db.parentLocked);
    db.busy = 0;
    var work = db.tx.claim(db.refund.id,null,false);
    assertNotNull(work); assertEquals("parent-payment",work.paymentTransaction());
    assertEquals(1100,work.amountMinor()); assertTrue(db.refund.processing);
    assertTrue(db.parentQuery.contains("r.paymentAttempted = true and r.paymentRef is null"));
  }

  @Test public void chargebackOrUnacceptedParentCannotInitiateARefund() {
    var db = new Fixture(); db.accepted = false;
    assertNull(db.tx.claim(db.refund.id,null,true));
    assertFalse(db.refund.processing);
  }

  @Test public void oneTpayRefundReferenceCannotBeAssignedToTwoParts() {
    var db = new Fixture(); db.busy = 0;
    var work = db.tx.claim(db.refund.id,null,false);
    db.duplicate = true;
    db.tx.finish(work,"REFUNDED","already-used-ref",false);
    assertEquals("REVIEW",db.refund.state); assertNull(db.refund.paymentRef);
  }

  private static class Fixture {
    boolean accepted = true, parentLocked, duplicate; long busy; String parentQuery;
    Order order = new Order(); ExternalTicketRefund refund = new ExternalTicketRefund();
    ExternalCheckout checkout = new ExternalCheckout(); ExternalRefundTransactions tx;
    Fixture() {
      order.setId(2L); order.setPurchaseId(UUID.randomUUID()); order.setTPayPaymentId("parent-payment");
      refund.id=UUID.randomUUID(); refund.orderId=2L; refund.environment="sandbox"; refund.state="PROVIDER_CONFIRMED";
      refund.amountMinor=1100; refund.nextCheckAt=Instant.now().minusSeconds(1);
      checkout.selection=new ExternalTicketSelection(); checkout.selection.providerCode="BILEDO";
      checkout.selection.environment="sandbox"; checkout.providerOrderRef="supplier-order";
      var parent = new Purchase() { @Override public boolean paymentAccepted() { return accepted; } };
      var db = (EntityManager)Proxy.newProxyInstance(EntityManager.class.getClassLoader(),new Class[]{EntityManager.class},(p,m,a) -> {
        if (m.getName().equals("refresh")) return null;
        if (m.getName().equals("find")) {
          if (a[0]==Order.class) return order;
          if (a[0]==ExternalTicketRefund.class) return refund;
          if (a[0]==ExternalCheckout.class) return checkout;
          if (a[0]==Purchase.class) { parentLocked = a.length == 3 && a[2] == LockModeType.PESSIMISTIC_WRITE; return parent; }
        }
        if (m.getName().equals("createQuery")) {
          String sql = a[0].toString();
          if (sql.contains("o.purchaseId")) parentQuery=sql;
          return Proxy.newProxyInstance(TypedQuery.class.getClassLoader(),new Class[]{TypedQuery.class},(q,op,args) -> {
            if (op.getName().equals("getSingleResult")) return sql.contains("o.purchaseId") ? busy : sql.contains("paymentRef") && duplicate ? 1L : 0L;
            return q;
          });
        }
        throw new AssertionError(m);
      });
      tx=new ExternalRefundTransactions() {{ em=db; }};
    }
  }
}
