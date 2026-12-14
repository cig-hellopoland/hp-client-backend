package pl.hellopoland.purchases;

import org.junit.Test;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;
import static pl.hellopoland.purchases.PurchaseTransactions.*;

/** Snapshot at the decision point, not at cart creation. */
public class PurchaseDeadlineTest {
  private static final Instant NOW = Instant.parse("2026-12-13T19:36:00Z");

  private Part biledo(long id, long seconds) {
    return new Part(id, "test", "BILEDO", "AWAITING_PAYMENT", 1400,
        NOW.plusSeconds(seconds), "sandbox", null);
  }

  private Part ht(long seconds) {
    return new Part(1, "test", "HELLOTICKET", "HT_READY", 2800,
        NOW.plusSeconds(seconds), null, null);
  }

  private Instant initial(Part... parts) {
    return paymentDeadline(NOW, List.of(parts), null, Map.of());
  }

  @Test public void actualDueDateControlsSingleBiledoTicket() {
    var reservation = biledo(3211, 600);
    assertEquals(Instant.parse("2026-12-13T19:43:00Z"), initial(reservation));
    assertEquals(NOW.plusSeconds(1200), initial(biledo(2, 3600)));
    assertEquals(NOW.plusSeconds(180), initial(biledo(2, 360)));
    assertNull(initial(biledo(2, 359)));
    assertNull(initial(biledo(2, -1)));
    assertNull(initial(new Part(2,"test","BILEDO","AWAITING_PAYMENT",1400,null,"sandbox",null)));
    assertNull(initial(new Part(2,"test","BILEDO","QUOTE",1400,NOW.plusSeconds(600),"sandbox",null)));
    assertNull(initial());
  }

  @Test public void shortestUsableHoldWinsRegardlessOfOrderOrProvider() {
    assertEquals(NOW.plusSeconds(420), initial(ht(2400),biledo(2,600)));
    assertEquals(NOW.plusSeconds(300), initial(biledo(2,600),ht(900)));
    assertEquals(NOW.plusSeconds(300), initial(biledo(3,480),biledo(2,600),ht(2400)));
    assertNull(initial(biledo(2,600),ht(779)));
    assertNull(initial(ht(1799)));
    assertEquals(NOW.plusSeconds(1200),initial(ht(2400)));
    assertNull(initial(new Part(2,"test","BILEDO","AWAITING_PAYMENT",1400,
        NOW.plusSeconds(600),"production",null)));
  }

  @Test public void freshCheckCanOnlyShortenAndMustCoverEverySupplier() {
    var first = biledo(2,600);
    var second = biledo(3,650);
    var parts = List.of(first,second);
    var cap = initial(first,second);
    var now = NOW.plusSeconds(15);
    assertNull(paymentDeadline(now, parts, cap, Map.of(2L,NOW.plusSeconds(600))));
    assertEquals(cap,paymentDeadline(now,parts,cap,Map.of(2L,NOW.plusSeconds(900),3L,NOW.plusSeconds(900))));
    assertEquals(NOW.plusSeconds(320),paymentDeadline(now,parts,cap,
        Map.of(2L,NOW.plusSeconds(600),3L,NOW.plusSeconds(500))));
    assertNull(paymentDeadline(now,parts,cap,Map.of(2L,NOW.plusSeconds(374),3L,NOW.plusSeconds(600))));
    assertEquals(cap,paymentDeadline(now,List.of(biledo(2,1200)),cap,Map.of(2L,NOW.plusSeconds(1200))));
  }

  @Test public void callbackAfterShortenedDeadlineCannotStartFulfilment() {
    Instant deadline = initial(biledo(2,600));
    assertTrue(PurchasePolicy.accepted(1400,1400,1400,deadline,deadline.minusMillis(1)));
    assertFalse(PurchasePolicy.accepted(1400,1400,1400,deadline,deadline));
    assertFalse(PurchasePolicy.accepted(1400,1400,1400,deadline,deadline.plusSeconds(1)));
    assertFalse(PurchasePolicy.accepted(1400,1400,1399,deadline,NOW));
  }
}
