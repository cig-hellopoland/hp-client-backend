package pl.hellopoland.externaltickets;

import jakarta.mail.MessagingException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.service.EmailService;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class ExternalTicketMailerTest {
  private final List<String> events = new ArrayList<>();
  private final ExternalTicketMailer mailer = new ExternalTicketMailer();
  private final ExternalTicketDelivery.Delivery ticket =
      new ExternalTicketDelivery.Delivery(3219L, "buyer@example.com", "https://example.invalid/tickets/test",
          "Jan Test", "test-payment", 1400, true, new ExternalTicketDelivery.TicketDocument(
              "Muzeum", "Normalny", java.time.Instant.EPOCH, List.of("test-code")));
  private boolean reject;
  private String enabled;

  @Before public void setup() {
    mailer.tickets = new ExternalTicketDelivery() {
      @Override public List<Long> awaitingDelivery() { return List.of(3219L); }
      @Override public Delivery claim(long id) { assertEquals(3219L,id); events.add("claim"); return ticket; }
      @Override public Delivery prepareCopy(String hash) {
        assertEquals("copy",hash); events.add("copy"); return ticket;
      }
      @Override public void delivered(long id) { assertEquals(3219L,id); events.add("sent"); }
    };
    mailer.email = new EmailService() {
      @Override public void sendIssuedTickets(ExternalTicketDelivery.Delivery delivery) throws MessagingException {
        assertSame(ticket, delivery);
        events.add("ticket");
        if (reject) throw new MessagingException("SMTP rejected");
      }
      @Override public void sendEmail(pl.hellopoland.service.Email other) {
        fail("Tickets must use the dedicated route");
      }
    };
    enabled = System.setProperty("mail.smtp.enabled","true");
  }

  @After public void restore() {
    if (enabled == null) System.clearProperty("mail.smtp.enabled");
    else System.setProperty("mail.smtp.enabled",enabled);
  }

  @Test public void scheduledAndHelpdeskUseTheSameDelivery() {
    mailer.deliverIssuedTickets();
    mailer.resend("copy");
    assertEquals(List.of("claim","ticket","sent","copy","ticket","sent"),events);
  }

  @Test public void smtpFailureIsNeverMarkedAsSent() {
    reject = true;
    mailer.deliverIssuedTickets();
    try { mailer.resend("copy"); fail("Expected delivery failure"); }
    catch (ConflictingException expected) {
      assertEquals(List.of("claim","ticket","copy","ticket"),events);
    }
  }

  @Test public void disabledMailNeverClaimsOrResends() {
    System.setProperty("mail.smtp.enabled","false");
    mailer.deliverIssuedTickets();
    try { mailer.resend("copy"); fail("Expected disabled mail error"); }
    catch (ConflictingException expected) { assertTrue(events.isEmpty()); }
  }
}
