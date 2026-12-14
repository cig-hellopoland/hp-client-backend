package pl.hellopoland.externaltickets;

import jakarta.mail.MessagingException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import pl.hellopoland.bo.Order;
import pl.hellopoland.bo.OrderEntry;
import pl.hellopoland.bo.OrderDateEntry;
import pl.hellopoland.bo.OrderSightEntry;
import pl.hellopoland.bo.SightEvent;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.service.EmailService;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.*;

import static org.junit.Assert.*;

public class ExternalTicketAddressCopyTest {
  private final Order order = new Order();
  private final ExternalCheckout checkout = new ExternalCheckout();
  private final ExternalTicketMailer mailer = new ExternalTicketMailer();
  private final List<ExternalTicketDelivery.Delivery> sent = new ArrayList<>();
  private final List<ExternalIssuedTicket> tickets = new ArrayList<>();
  private String enabled, api;

  @Before public void setup() {
    enabled = System.setProperty("mail.smtp.enabled", "true");
    api = System.setProperty("base.url", "https://example.invalid/v1");
    order.setDetails(new pl.hellopoland.bo.OrderDetails());
    order.getDetails().setEmail("buyer@example.test");
    order.getDetails().setFirstName("Buyer");
    order.setStatus(Order.Status.CONFIRMED);
    order.setTicketProviderCode("BILEDO");
    checkout.orderId = 3220L;
    checkout.orderEntryId = 10L;
    checkout.deliveryToken = UUID.randomUUID();
    checkout.state = ExternalCheckout.State.ISSUED;
    checkout.selection = new ExternalTicketSelection();
    checkout.selection.environment = "sandbox";
    checkout.selection.providerCode = "BILEDO";
    checkout.selection.entryAt = Instant.EPOCH;
    var active = new ExternalIssuedTicket();
    active.accessCode = "TEST-001";
    tickets.add(active);
    var entry = new OrderEntry();
    entry.setUnitPrice(1400);
    entry.setName("Normalny");
    entry.setDateEntry(new OrderDateEntry());
    var sight = new OrderSightEntry();
    sight.setSightEvent(new SightEvent());
    sight.getSightEvent().setName("Muzeum");
    entry.getDateEntry().setSightEntry(sight);
    mailer.tickets = new ExternalTicketDelivery() {{
      em = (EntityManager) Proxy.newProxyInstance(EntityManager.class.getClassLoader(),
          new Class<?>[]{EntityManager.class}, (proxy, method, args) -> {
            if ("find".equals(method.getName())) {
              if (args[0] == Order.class) return order;
              if (args[0] == OrderEntry.class) return entry;
              if (args[0] == ExternalCheckout.class) return checkout;
            }
            if (!"createQuery".equals(method.getName())) throw new AssertionError(method);
            var statement = (String) args[0];
            var type = args[1];
            var params = new HashMap<Object,Object>();
            return Proxy.newProxyInstance(TypedQuery.class.getClassLoader(), new Class<?>[]{TypedQuery.class},
                (q, op, values) -> {
                  switch (op.getName()) {
                    case "setParameter": params.put(values[0], values[1]); return q;
                    case "setLockMode": assertEquals(LockModeType.PESSIMISTIC_WRITE, values[0]); return q;
                    case "getResultList":
                      if (type == ExternalCheckout.class) {
                        assertEquals("child", params.get("hash"));
                        assertEquals(ExternalCheckout.State.ISSUED, params.get("issued"));
                        assertEquals(Order.Status.CONFIRMED, params.get("confirmed"));
                        return checkout.state == params.get("issued") && order.getStatus() == params.get("confirmed")
                            ? List.of(checkout) : List.of();
                      }
                      assertEquals(ExternalIssuedTicket.class, type);
                      assertEquals(checkout.orderId, params.get("id"));
                      assertTrue(statement.contains("providerStatus = 'sold'"));
                      return tickets;
                    default: throw new AssertionError(op);
                  }
                });
          });
    }};
    mailer.email = new EmailService() {
      @Override public void sendIssuedTickets(ExternalTicketDelivery.Delivery delivery) throws MessagingException {
        sent.add(delivery);
      }
    };
  }

  @After public void restore() {
    if (enabled == null) System.clearProperty("mail.smtp.enabled"); else System.setProperty("mail.smtp.enabled",enabled);
    if (api == null) System.clearProperty("base.url"); else System.setProperty("base.url",api);
  }

  @Test public void addressCopyDoesNotChangeBuyerOrConsumeNormalDelivery() {
    var token = checkout.deliveryToken;
    var result = mailer.resendToEmail("child","  other@example.test  ");
    assertArrayEquals(new String[]{"other@example.test"}, result.validSentAddresses);
    assertEquals("buyer@example.test", order.getDetails().getEmail());
    assertNull(checkout.deliveryAttemptedAt);
    assertNull(checkout.deliverySentAt);
    assertEquals("other@example.test", sent.get(0).email());
    assertEquals("", sent.get(0).buyerName());
    assertEquals(List.of("TEST-001"), sent.get(0).document().codes());
    assertTrue(sent.get(0).url().endsWith(token.toString()));
    mailer.resend("child");
    assertEquals(2, sent.size());
    assertEquals("buyer@example.test", sent.get(1).email());
    assertEquals("Buyer", sent.get(1).buyerName());
    assertEquals(sent.get(0).document(), sent.get(1).document());
    assertEquals(sent.get(0).url(), sent.get(1).url());
    assertNotNull(checkout.deliverySentAt);
  }

  @Test public void rejectsMalformedAddressesWithoutFallingBackToBuyer() {
    for (String value : new String[]{null, "", " ", "bad", "one@example.test,two@example.test",
        "name <one@example.test>", "one@example.test\r\nBcc: other@example.test"}) {
      rejected(() -> mailer.resendToEmail("child",value));
    }
    assertNull(checkout.deliveryAttemptedAt);
  }

  @Test public void noMailForExpiredRefundedCancelledOrEmptyOrder() {
    for (var state : List.of(ExternalCheckout.State.EXPIRED, ExternalCheckout.State.REFUNDED,
        ExternalCheckout.State.REVIEW, ExternalCheckout.State.WAITING_TICKETS)) {
      checkout.state = state;
      rejected(() -> mailer.resend("child"));
      rejected(() -> mailer.resendToEmail("child","other@example.test"));
    }
    checkout.state = ExternalCheckout.State.ISSUED;
    order.setStatus(Order.Status.CANCELLED);
    rejected(() -> mailer.resend("child"));
    order.setStatus(Order.Status.CONFIRMED);
    tickets.clear();
    rejected(() -> mailer.resendToEmail("child","other@example.test"));
  }

  private void rejected(Runnable action) {
    try { action.run(); fail("Expected rejection"); }
    catch (ConflictingException expected) { assertTrue(sent.isEmpty()); }
  }
}
