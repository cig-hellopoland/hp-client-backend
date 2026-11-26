package pl.hellopoland.externaltickets;

import jakarta.ejb.Schedule;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.security.enterprise.SecurityContext;
import jakarta.mail.MessagingException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import pl.hellopoland.bo.Order;
import pl.hellopoland.bo.OrderDetails;
import pl.hellopoland.bo.OrderEntry;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.exception.email.EmailSendingException;
import pl.hellopoland.exception.notfound.ResourceNotFoundException;
import pl.hellopoland.service.Email;
import pl.hellopoland.service.EmailService;
import java.lang.reflect.Proxy;
import java.security.Principal;
import java.time.Instant;
import java.util.*;
import static org.junit.Assert.*;

public class ExternalRefundMailTest {
  private String previousSmtp;
  @Before public void enableMail() {
    previousSmtp = System.getProperty("mail.smtp.enabled");
    System.setProperty("mail.smtp.enabled", "true");
  }
  @After public void restoreMail() {
    if (previousSmtp == null) System.clearProperty("mail.smtp.enabled");
    else System.setProperty("mail.smtp.enabled", previousSmtp);
  }

  @Test public void waitsForPaymentCompletionAndSendsOnlyOncePerTicket() {
    var db = new Database();
    for (String state : List.of("REQUESTED", "PROVIDER_PENDING", "PROVIDER_CONFIRMED", "TPAY_PENDING", "REVIEW")) {
      db.refund.state = state;
      db.mailer.run();
      assertEquals(0, db.mail.sent.size());
      assertNull(db.refund.mailAttemptedAt);
    }
    db.refund.state = "REFUNDED";
    db.mailer.run();
    db.mailer.run();
    db.mailer.resend("order-hash", db.refund.id, "operator-retry-key-123");
    assertEquals(1, db.mail.sent.size());
    assertEquals("SENT", ExternalRefundDelivery.status(db.refund));
    assertNotNull(db.refund.mailSentAt);
    assertEquals("system", db.refund.mailAttemptedBy);
    Email message = db.mail.sent.getFirst();
    assertEquals("buyer@example.test", message.recipientEmail);
    assertTrue(message.subject.startsWith("[TEST]"));
    assertTrue(message.msg.contains("12,30 PLN"));
    assertTrue(message.msg.contains("Normalny (1 szt.)"));
    assertTrue(message.msg.contains("pozostałe bilety"));
    assertFalse(message.msg.contains("TPAY_PENDING"));
  }

  @Test public void smtpFailureRequiresExplicitRetryAndNeverRepeatsThePaymentRefund() {
    var db = new Database();
    db.mail.fail = true;
    db.mailer.run();
    db.mailer.run();
    assertEquals(1, db.mail.attempts);
    assertEquals("REFUNDED", db.refund.state);
    assertEquals("REVIEW", ExternalRefundDelivery.status(db.refund));
    assertNull(db.refund.mailSentAt);
    db.mail.fail = false;
    db.mailer.resend("order-hash", db.refund.id, "operator-retry-key-123");
    assertEquals(2, db.mail.attempts);
    assertEquals("SENT", ExternalRefundDelivery.status(db.refund));
    assertEquals("operator", db.refund.mailAttemptedBy);
    assertEquals("REFUNDED", db.refund.state);
  }

  @Test public void lostResponseOrProcessCrashIsNotAutomaticallyResentAndStaleResultIsIgnored() {
    var db = new Database();
    var first = db.claim(db.refund.id, null, null);
    assertEquals("SENDING", ExternalRefundDelivery.status(db.refund));
    assertNull(db.claim(db.refund.id, null, null));
    expectFailure(ConflictingException.class, () -> db.claim(db.refund.id, "order-hash", "manual-attempt-key-123"));
    db.refund.mailAttemptedAt = Instant.now().minusSeconds(601);
    db.mailer.run();
    assertEquals(0, db.mail.attempts);
    assertEquals("REVIEW", ExternalRefundDelivery.status(db.refund));
    var second = db.claim(db.refund.id, "order-hash", "manual-attempt-key-123");
    db.finish(first, true);
    assertNull(db.refund.mailSentAt);
    db.finish(second, false);
    assertNull(db.claim(db.refund.id, "order-hash", "manual-attempt-key-123"));
    assertEquals("REVIEW", ExternalRefundDelivery.status(db.refund));
  }

  @Test public void disabledSmtpAndMissingRecipientNeverPretendMailWasSent() {
    var db = new Database();
    System.setProperty("mail.smtp.enabled", "false");
    db.mailer.run();
    assertNull(db.refund.mailAttemptedAt);
    expectFailure(EmailSendingException.class, () -> db.mailer.resend("order-hash", db.refund.id, "manual-attempt-key-123"));
    System.setProperty("mail.smtp.enabled", "true");
    db.order.getDetails().setEmail(" ");
    db.mailer.run();
    assertEquals("REVIEW", ExternalRefundDelivery.status(db.refund));
    assertNull(db.refund.mailSentAt);
    assertEquals(0, db.mail.attempts);
  }

  @Test public void manualMailChecksOrderOwnershipAndPaymentCompletion() {
    var db = new Database();
    expectFailure(ResourceNotFoundException.class, () -> db.claim(db.refund.id, "other-order", "manual-attempt-key-123"));
    expectFailure(ConflictingException.class, () -> db.claim(db.refund.id, "order-hash", null));
    db.refund.state = "PROVIDER_CONFIRMED";
    assertNull(db.claim(db.refund.id, "order-hash", "manual-attempt-key-123"));
    assertNull(db.refund.mailAttemptedAt);
    assertEquals(0, db.mail.attempts);
  }

  @Test public void bothSchedulersRunEveryTenMinutesAndSmtpIsOutsideTheDatabaseTransaction() throws Exception {
    assertEquals("*/10", ExternalRefundWorker.class.getMethod("run").getAnnotation(Schedule.class).minute());
    assertEquals("*/10", ExternalRefundMailer.class.getMethod("run").getAnnotation(Schedule.class).minute());
    assertEquals(TransactionAttributeType.NOT_SUPPORTED,
        ExternalRefundMailer.class.getAnnotation(TransactionAttribute.class).value());
    assertEquals(TransactionAttributeType.NOT_SUPPORTED,
        EmailService.class.getMethod("sendEmailWithTimeout", Email.class, int.class)
            .getAnnotation(TransactionAttribute.class).value());
  }

  private static void expectFailure(Class<? extends RuntimeException> type, Runnable action) {
    try { action.run(); fail("Expected " + type.getSimpleName()); }
    catch (RuntimeException failure) { assertTrue(type.isInstance(failure)); }
  }

  private static class Mail extends EmailService {
    int attempts;
    boolean fail;
    final List<Email> sent = new ArrayList<>();
    @Override public void sendEmailWithTimeout(Email message, int timeoutMillis) throws MessagingException {
      assertEquals(30000, timeoutMillis);
      attempts++;
      if (fail) throw new MessagingException("Test SMTP failure");
      sent.add(message);
    }
  }

  private static class Database extends ExternalRefundDelivery {
    final ExternalTicketRefund refund = new ExternalTicketRefund();
    final Order order = new Order();
    final OrderEntry entry = new OrderEntry();
    final ExternalCheckout checkout = new ExternalCheckout();
    final Mail mail = new Mail();
    final ExternalRefundMailer mailer = new ExternalRefundMailer();

    Database() {
      refund.id = UUID.randomUUID();
      refund.orderId = 10L;
      refund.amountMinor = 1230;
      refund.environment = "sandbox";
      refund.state = "REFUNDED";
      order.setHash("order-hash");
      order.setDetails(new OrderDetails());
      order.getDetails().setEmail("buyer@example.test");
      entry.setName("Normalny");
      checkout.orderEntryId = 20L;
      mailer.deliveries = this;
      mailer.email = mail;
      ctx = (SecurityContext) Proxy.newProxyInstance(SecurityContext.class.getClassLoader(), new Class<?>[]{SecurityContext.class},
          (proxy, method, args) -> (Principal) () -> "operator");
      em = (EntityManager) Proxy.newProxyInstance(EntityManager.class.getClassLoader(), new Class<?>[]{EntityManager.class},
          (proxy, method, args) -> {
            if (method.getName().equals("find")) {
              if (args[0] == ExternalTicketRefund.class) return refund.id.equals(args[1]) ? refund : null;
              if (args[0] == Order.class) return order;
              if (args[0] == OrderEntry.class) return entry;
              if (args[0] == ExternalCheckout.class) return checkout;
            }
            if (method.getName().equals("createQuery")) {
              return Proxy.newProxyInstance(TypedQuery.class.getClassLoader(), new Class<?>[]{TypedQuery.class},
                  (query, operation, parameters) -> switch (operation.getName()) {
                    case "setMaxResults" -> query;
                    case "getResultList" -> "REFUNDED".equals(refund.state) && refund.mailAttemptedAt == null
                        && !refund.mailReview && refund.mailSentAt == null ? List.of(refund.id) : List.of();
                    default -> throw new AssertionError(operation);
                  });
            }
            throw new AssertionError(method);
          });
    }
  }
}
