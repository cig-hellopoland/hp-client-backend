package pl.hellopoland.externaltickets;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Schedule;
import jakarta.ejb.Singleton;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.inject.Inject;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import pl.hellopoland.dto.EmailSendingReportDTO;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.exception.notfound.ResourceNotFoundException;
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
          send(delivery, true);
        }
      } catch (RuntimeException failure) {
        LOG.log(System.Logger.Level.WARNING, "External ticket email needs review for order {0}", id);
      }
    }
  }

  @RolesAllowed({"root", "admin", "helpdesk_support"})
  public EmailSendingReportDTO resend(String hash) {
    return copy(hash, null);
  }

  @RolesAllowed({"root", "admin", "helpdesk_support"})
  public EmailSendingReportDTO resendToEmail(String hash, String email) {
    String address = email == null ? "" : email.strip();
    try {
      if (address.isEmpty() || email.indexOf('\r') >= 0 || email.indexOf('\n') >= 0) {
        throw new AddressException();
      }
      var mailbox = new InternetAddress(address, true);
      mailbox.validate();
      if (mailbox.isGroup() || !address.equals(mailbox.getAddress())) throw new AddressException();
    } catch (AddressException invalid) {
      throw new ConflictingException("Podaj jeden poprawny adres e-mail.");
    }
    return copy(hash, address);
  }

  private EmailSendingReportDTO copy(String hash, String recipient) {
    if (!Boolean.getBoolean("mail.smtp.enabled")) {
      throw new ConflictingException("Wysyłka poczty jest wyłączona.");
    }
    ExternalTicketDelivery.Delivery delivery;
    try {
      delivery = recipient == null ? tickets.prepareCopy(hash) : tickets.prepareAddressCopy(hash, recipient);
    } catch (ResourceNotFoundException missing) {
      throw new ConflictingException("Zamówienie nie ma aktywnych biletów do wysłania.");
    }
    send(delivery, recipient == null);
    var report = new EmailSendingReportDTO();
    report.validSentAddresses = new String[]{delivery.email()};
    return report;
  }

  private void send(ExternalTicketDelivery.Delivery delivery, boolean toBuyer) {
    try {
      email.sendIssuedTickets(delivery);
      if (toBuyer) {
        tickets.delivered(delivery.orderId());
        LOG.log(System.Logger.Level.INFO, "External ticket delivery recorded order=" + delivery.orderId());
      } else {
        LOG.log(System.Logger.Level.INFO, "External ticket address copy accepted order=" + delivery.orderId());
      }
    } catch (Exception failure) {
      throw new ConflictingException("Nie udało się potwierdzić wysyłki. Sprawdź skrzynkę przed ponowieniem.");
    }
  }
}
