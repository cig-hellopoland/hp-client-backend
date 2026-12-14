package pl.hellopoland.service;

import jakarta.activation.DataHandler;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;
import pl.hellopoland.externaltickets.ExternalTicketDelivery.Delivery;
import pl.hellopoland.externaltickets.TicketQr;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

/** An offline copy of the active tickets, plus the link to their current printable version. */
final class IssuedTicketEmail {
  private static final DateTimeFormatter DATE = DateTimeFormatter
      .ofPattern("EEEE, dd.MM.uuuu, HH:mm", Locale.forLanguageTag("pl-PL"))
      .withZone(ZoneId.of("Europe/Warsaw"));
  private static final String SENDER = "Hello! Poland – Bilety";
  private static final String INTRO = "Pokaż kod QR przy wejściu. Każdy bilet ma osobny kod.";
  private static final String LINK = "Otwórz bilety do wydruku";
  private static final String TEST = "Bilet testowy. Nie uprawnia do wejścia.";

  private IssuedTicketEmail() {}

  static String sender(Delivery delivery) {
    return (delivery.sandbox() ? "[TST] " : "") + SENDER;
  }

  static MimeMultipart content(Delivery delivery) throws MessagingException {
    var doc = delivery.document();
    if (doc.codes().isEmpty()) throw new MessagingException("No active tickets");
    var date = DATE.format(doc.entry());
    var price = BigDecimal.valueOf(delivery.unitPriceMinor(), 2).toPlainString().replace('.', ',') + " PLN";
    var greeting = delivery.buyerName() == null || delivery.buyerName().isBlank()
        ? "Dzień dobry!" : "Witaj " + delivery.buyerName() + ",";
    boolean hasTransaction = delivery.transaction() != null && !delivery.transaction().isBlank();
    var reference = hasTransaction ? delivery.transaction() : String.valueOf(delivery.orderId());
    var label = hasTransaction ? "Numer transakcji" : "Numer zamówienia";
    var text = new StringBuilder(greeting).append("\n\n").append(INTRO).append('\n');
    var html = new StringBuilder("""
        <!doctype html><html lang="pl"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1"></head>
        <body style="margin:0;background:#fff;color:#27274b;font:15px/1.5 Arial,sans-serif">
        <div style="max-width:680px;margin:0 auto;padding:16px">
        """);
    html.append("<p>").append(escape(greeting)).append("</p><p>").append(INTRO).append("</p>");
    if (delivery.sandbox()) {
      text.append(TEST).append('\n');
      html.append("<p style=\"color:#bd1234\"><strong>").append(TEST).append("</strong></p>");
    }
    text.append(label).append(": ").append(reference).append('\n')
        .append(doc.offer()).append('\n').append(date).append('\n');
    var related = new MimeMultipart("related");
    var page = new MimeBodyPart();
    related.addBodyPart(page);
    for (String code : doc.codes()) {
      var seat = doc.labels().get(code);
      var cid = UUID.randomUUID() + "@hello-poland.pl";
      text.append('\n').append(doc.variant()).append(" · ").append(price).append('\n');
      html.append("""
          <table role="presentation" width="100%" cellpadding="0" cellspacing="0"
           style="width:100%;table-layout:fixed;border-collapse:collapse;border:2px solid #e31945;margin:22px 0;color:#27274b;font:14px/1.45 Arial,sans-serif">
          """)
          .append(row(label, reference)).append(row("Wydarzenie", doc.offer())).append(row("Data i godzina", date));
      if (seat != null && !seat.isBlank()) {
        text.append("Miejsce: ").append(seat).append('\n');
        html.append(row("Miejsce", seat));
      }
      text.append("Numer biletu: ").append(code).append('\n');
      html.append("""
          <tr><td colspan="2" align="center" bgcolor="#ffffff" style="padding:10px 0">
          <img width="240" height="240" alt="Kod QR biletu" style="display:block;width:240px;max-width:100%%;height:auto;margin:auto" src="cid:%s">
          </td></tr>
          """.formatted(cid))
          .append(row("Bilet", doc.variant())).append(row("Numer biletu", code))
          .append(row("Cena", price)).append("</table>");
      var image = new MimeBodyPart();
      image.setDataHandler(new DataHandler(new ByteArrayDataSource(TicketQr.png(code), "image/png")));
      image.setContentID("<" + cid + ">");
      image.setDisposition(Part.INLINE);
      related.addBodyPart(image);
    }
    text.append('\n').append(LINK).append(": ").append(delivery.url());
    html.append("<p style=\"text-align:center\"><a style=\"color:#bd1234;font-weight:bold\" href=\"")
        .append(escape(delivery.url())).append("\">").append(LINK).append("</a></p>")
        .append("<p style=\"text-align:center;color:#575772;font-size:13px\">Hello! Poland</p></div></body></html>");
    page.setText(html.toString(), "UTF-8", "html");
    var rich = new MimeBodyPart();
    rich.setContent(related);
    var plain = new MimeBodyPart();
    plain.setText(text.toString(), "UTF-8");
    var alternatives = new MimeMultipart("alternative");
    alternatives.addBodyPart(plain);
    alternatives.addBodyPart(rich);
    return alternatives;
  }

  private static String row(String label, String value) {
    return """
        <tr><td width="32%%" style="padding:8px;color:#bd1234;border:1px dotted #e31945">%s</td>
        <td style="padding:8px;border:1px dotted #e31945;overflow-wrap:anywhere;word-break:break-word">%s</td></tr>
        """.formatted(label, escape(value));
  }

  private static String escape(String text) {
    return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
  }
}
