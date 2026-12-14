package pl.hellopoland.service;

import jakarta.ejb.LocalBean;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.mail.*;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.eclipse.angus.mail.smtp.SMTPTransport;

import java.io.UnsupportedEncodingException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.Properties;
import org.apache.commons.lang3.StringUtils;
import pl.hellopoland.exception.email.PasswordChangedEmailException;
import pl.hellopoland.externaltickets.ExternalTicketDelivery.Delivery;

@LocalBean
@Stateless
public class EmailService extends ServiceSuperclass {
  private final Logger logger = System.getLogger(this.getClass().getName());
  private static final String MAIL_PERSONAL = "Bilety Hello Poland";
  private static final String MAIL_USERNAME_PROPERTY = "mail.username";
  private static final String MAIL_PASSWORD_PROPERTY = "mail.password";
  private static final String MAIL_SMTP_HOST_PROPERTY = "mail.smtp.host";
  private static final String MAIL_SMTP_PORT_PROPERTY = "mail.smtp.port";
  private static final String MAIL_SMTP_AUTH_PROPERTY = "mail.smtp.auth";
  private static final String MAIL_SMTP_SOCKET_FACTORY_CLASS_PROPERTY =
      "mail.smtp.socketFactory.class";
  private static final String MAIL_SMTP_STARTTLS_ENABLE_PROPERTY = "mail.smtp.starttls.enable";
  private static final String MAIL_SMTP_ENABLED_PROPERTY = "mail.smtp.enabled";
  private static final String MAIL_REDIRECT_ALL_TO_PROPERTY = "mail.redirect.all.to";

  /** Only issued tickets retain the buyer when test mail redirection is enabled. */
  @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
  public void sendIssuedTickets(Delivery delivery)
      throws MessagingException, UnsupportedEncodingException {
    String sender = IssuedTicketEmail.sender(delivery);
    sendEmail(new Email(delivery.email(), sender, null), sender, false, 30000, delivery);
  }

  public void sendEmail(Email parameterObject)
      throws MessagingException, UnsupportedEncodingException {
    sendEmail(parameterObject, MAIL_PERSONAL, false);
  }

  public void sendEmail(Email parameterObject, String senderName)
      throws MessagingException, UnsupportedEncodingException {
    sendEmail(parameterObject, senderName, false);
  }

  public void sendHtmlEmail(Email parameterObject, String senderName)
      throws MessagingException, UnsupportedEncodingException {
    sendEmail(parameterObject, senderName, true);
  }

  @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
  public void sendEmailWithTimeout(Email parameterObject, int timeoutMillis)
      throws MessagingException, UnsupportedEncodingException {
    if (timeoutMillis <= 0) throw new IllegalArgumentException("Positive mail timeout required");
    sendEmail(parameterObject, MAIL_PERSONAL, false, timeoutMillis, null);
  }

  public void sendPasswordChangedEmail(String login, String password) {
    String helpdesk = StringUtils.trimToNull(
        System.getProperty("mail.partner.credentials.recipient"));
    try {
      if (helpdesk == null) {
        throw new MessagingException("Missing mail.partner.credentials.recipient");
      }
      sendEmail(new Email(login, helpdesk, "Zmiana danych logowania - Hello Poland",
          "Dane logowania zostały zmienione.\nLogin: " + login + "\nHasło: " + password),
          "Hello Poland");
    } catch (MessagingException | UnsupportedEncodingException e) {
      logger.log(Level.ERROR, "Password change email failed for login: " + login, e);
      throw new PasswordChangedEmailException();
    }
  }

  void setRecipients(MimeMessage message, Email email) throws MessagingException {
    String recipient = redirectRecipientIfConfigured(email.recipientEmail);
    message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(recipient));
    if (StringUtils.isNotBlank(email.ccEmail)) {
      String copyRecipient = redirectRecipientIfConfigured(email.ccEmail);
      if (!recipient.equalsIgnoreCase(copyRecipient)) {
        message.setRecipients(Message.RecipientType.CC, InternetAddress.parse(copyRecipient));
      }
    }
  }

  private static InternetAddress singleMailbox(String value) throws MessagingException {
    if (StringUtils.isBlank(value) || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
      throw new MessagingException("Invalid ticket mailbox");
    }
    var mailbox = new InternetAddress(value.trim(), true);
    if (mailbox.isGroup()) throw new MessagingException("Ticket mailbox must be a single address");
    mailbox.validate();
    return mailbox;
  }

  private void setTicketRecipients(MimeMessage message, String buyer) throws MessagingException {
    var recipient = singleMailbox(buyer);
    message.setRecipient(Message.RecipientType.TO, recipient);
    String redirect = System.getProperty(MAIL_REDIRECT_ALL_TO_PROPERTY);
    if (StringUtils.isNotBlank(redirect)) {
      var copy = singleMailbox(redirect);
      if (!recipient.getAddress().equalsIgnoreCase(copy.getAddress())) {
        message.setRecipient(Message.RecipientType.BCC, copy);
      }
    }
  }

  private void sendEmail(Email parameterObject, String senderName, boolean html)
      throws MessagingException, UnsupportedEncodingException {
    sendEmail(parameterObject, senderName, html, 0, null);
  }

  private void sendEmail(Email parameterObject, String senderName, boolean html, int timeoutMillis, Delivery delivery)
      throws MessagingException, UnsupportedEncodingException {
    boolean tickets = delivery != null;
    if (!Boolean.TRUE.toString().equals(System.getProperty(MAIL_SMTP_ENABLED_PROPERTY))) {
      if (tickets) throw new MessagingException("Ticket SMTP delivery is disabled");
      logger.log(Level.WARNING, "SMTP Integration is disabled");
      logger.log(Level.INFO, "Email:\n"
          + "To: " + redirectRecipientIfConfigured(parameterObject.recipientEmail) + "\n"
          + "Subject: " + parameterObject.subject + "\n"
          + "Body: [omitted]"
      );
      return;
    }

    var mailProperties = getSessionProperties();
    if (timeoutMillis > 0) {
      for (String name : new String[]{"mail.smtp.connectiontimeout", "mail.smtp.timeout", "mail.smtp.writetimeout"}) {
        mailProperties.setProperty(name, Integer.toString(timeoutMillis));
      }
    }
    var session = createSessionForEmail(mailProperties);
    var message = new MimeMessage(session);
    try {
      message
          .setFrom(new InternetAddress(System.getProperty(MAIL_USERNAME_PROPERTY), senderName, "UTF-8"));
      if (tickets) setTicketRecipients(message, parameterObject.recipientEmail);
      else setRecipients(message, parameterObject);
      message.setSubject(parameterObject.subject, "UTF-8");
      if (tickets) {
        message.setContent(IssuedTicketEmail.content(delivery));
      } else {
        var mimeBodyPart = new MimeBodyPart();
        if (html) {
          mimeBodyPart.setContent(parameterObject.msg, "text/html; charset=UTF-8");
        } else {
          mimeBodyPart.setText(parameterObject.msg, "UTF-8");
        }
        var multipart = new MimeMultipart();
        multipart.addBodyPart(mimeBodyPart);
        message.setContent(multipart);
      }
      try (SMTPTransport transport = (SMTPTransport) session.getTransport("smtp")) {
        transport.connect();
        transport.setReportSuccess(false);
        transport.sendMessage(message, message.getAllRecipients());
        if (tickets) {
          logger.log(Level.INFO, "Issued ticket SMTP accepted, bcc="
              + (message.getRecipients(Message.RecipientType.BCC) != null));
        } else {
          for (Address addr : message.getAllRecipients()) {
            logger.log(Level.INFO, "Email has been sent to " + addr);
          }
        }
      }
    } catch (MessagingException | UnsupportedEncodingException e) {
      if (tickets) {
        logger.log(Level.ERROR, "Ticket email failed: " + e.getClass().getSimpleName());
      } else {
        logger.log(Level.ERROR, "Sending an email failed: " + redirectRecipientIfConfigured(parameterObject.recipientEmail));
        logger.log(Level.ERROR, e.getLocalizedMessage());
      }
      throw e;
    }
  }

  private String redirectRecipientIfConfigured(String recipientEmail) {
    String redirectEmail = System.getProperty(MAIL_REDIRECT_ALL_TO_PROPERTY);
    if (StringUtils.isBlank(redirectEmail)) {
      return recipientEmail;
    }

    redirectEmail = redirectEmail.trim();
    logger.log(Level.INFO,
        "Redirecting email recipient from " + recipientEmail + " to " + redirectEmail);
    return redirectEmail;
  }

  private Properties getSessionProperties() {
    Properties properties = new Properties();
    properties.put(MAIL_SMTP_HOST_PROPERTY, System.getProperty(MAIL_SMTP_HOST_PROPERTY));
    properties.put(MAIL_SMTP_PORT_PROPERTY, System.getProperty(MAIL_SMTP_PORT_PROPERTY));
    properties.put(MAIL_SMTP_AUTH_PROPERTY, System.getProperty(MAIL_SMTP_AUTH_PROPERTY));
    if (System.getProperty(MAIL_SMTP_SOCKET_FACTORY_CLASS_PROPERTY) != null) {
      properties.put(MAIL_SMTP_SOCKET_FACTORY_CLASS_PROPERTY,
          System.getProperty(MAIL_SMTP_SOCKET_FACTORY_CLASS_PROPERTY));
    }
    if (System.getProperty(MAIL_SMTP_STARTTLS_ENABLE_PROPERTY) != null) {
      properties.put(MAIL_SMTP_STARTTLS_ENABLE_PROPERTY,
          System.getProperty(MAIL_SMTP_STARTTLS_ENABLE_PROPERTY));
    }
    return properties;
  }

  protected Session createSessionForEmail(Properties properties) {
    return Session.getInstance(properties, new Authenticator() {
      @Override
      protected PasswordAuthentication getPasswordAuthentication() {
        return new PasswordAuthentication(System.getProperty(MAIL_USERNAME_PROPERTY),
            System.getProperty(MAIL_PASSWORD_PROPERTY));
      }
    });
  }

}
