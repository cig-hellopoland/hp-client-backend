package pl.hellopoland.externaltickets;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Singleton;
import jakarta.ejb.Schedule;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.inject.Inject;
import pl.hellopoland.exception.email.EmailSendingException;
import pl.hellopoland.service.Email;
import pl.hellopoland.service.EmailService;
import java.util.UUID;

@Singleton
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class ExternalRefundMailer {
  private static final System.Logger LOG = System.getLogger(ExternalRefundMailer.class.getName());
  @Inject ExternalRefundDelivery deliveries;
  @Inject EmailService email;

  @Schedule(hour = "*", minute = "*/10", persistent = false)
  public void run() {
    if (!Boolean.getBoolean("mail.smtp.enabled")) return;
    for (var id : deliveries.pending()) {
      try {
        var delivery = deliveries.claim(id, null, null);
        if (delivery != null) send(delivery);
      } catch (RuntimeException failure) {
        LOG.log(System.Logger.Level.WARNING, "External refund email needs review for refund {0}", id);
      }
    }
  }

  @RolesAllowed({"root", "admin", "helpdesk_support"})
  public void resend(String hash, UUID id, String requestKey) {
    if (!Boolean.getBoolean("mail.smtp.enabled")) throw new EmailSendingException("Wysyłka poczty jest wyłączona.");
    var delivery = deliveries.claim(id, hash, requestKey);
    if (delivery != null) send(delivery);
  }

  private void send(ExternalRefundDelivery.Delivery delivery) {
    try {
      email.sendEmailWithTimeout(new Email(delivery.email(), delivery.subject(), delivery.body()), 30000);
    } catch (Exception failure) {
      deliveries.finish(delivery, false);
      throw new EmailSendingException("Nie potwierdzono wysyłki maila o zwrocie. Sprawdź stan w Helpdesku.");
    }
    // If persisting success fails, keep the attempt for review rather than automatically sending again.
    deliveries.finish(delivery, true);
  }
}
