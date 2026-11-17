package pl.hellopoland.externaltickets;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Schedule;
import jakarta.ejb.Singleton;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.inject.Inject;
import pl.hellopoland.exception.email.EmailSendingException;
import pl.hellopoland.service.Email;
import pl.hellopoland.service.EmailService;

@Singleton
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class ExternalTicketMailer {
  private static final System.Logger LOG = System.getLogger(ExternalTicketMailer.class.getName());

  @Inject
  ExternalTicketDelivery tickets;
  @Inject
  EmailService email;

  @Schedule(hour = "*", minute = "*", persistent = false)
  public void deliverIssuedTickets() {
    if (!Boolean.getBoolean("mail.smtp.enabled")) return;
    for (var id : tickets.awaitingDelivery()) {
      try {
        var delivery = tickets.claim(id);
        if (delivery != null) {
          send(delivery);
        }
      } catch (RuntimeException failure) {
        LOG.log(System.Logger.Level.WARNING, "External ticket email needs review for order {0}", id);
      }
    }
  }

  @RolesAllowed({"root", "admin", "helpdesk_support"})
  public void resend(String hash) {
    if (!Boolean.getBoolean("mail.smtp.enabled")) {
      throw new EmailSendingException("Wysyłka poczty jest wyłączona.");
    }
    send(tickets.prepareCopy(hash));
  }

  private void send(ExternalTicketDelivery.Delivery delivery) {
    try {
      email.sendEmail(new Email(delivery.email(), "Bilety HelloPoland",
          "Twoje bilety są gotowe. Aby wyświetlić lub wydrukować bilety, otwórz:\n" + delivery.url()));
      tickets.delivered(delivery.orderId());
    } catch (Exception failure) {
      throw new EmailSendingException("Nie udało się wysłać biletu.");
    }
  }
}
