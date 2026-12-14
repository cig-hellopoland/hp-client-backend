package pl.hellopoland.rest.market;

import pl.hellopoland.externaltickets.TicketQr;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import pl.hellopoland.externaltickets.ExternalTicketDelivery;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.UUID;

@RequestScoped
@Path("/market/orders/external/tickets")
public class ExternalTicketDocumentRestService {
  @Inject
  ExternalTicketDelivery tickets;

  @GET
  @Path("/{token}")
  @Produces(MediaType.TEXT_HTML)
  public Response ticket(@PathParam("token") UUID token) {
    return Response.ok(render(tickets.document(token)), "text/html; charset=UTF-8")
        .header("Cache-Control", "no-store")
        .header("Referrer-Policy", "no-referrer")
        .header("X-Robots-Tag", "noindex, nofollow")
        .header("Content-Security-Policy", "default-src 'none'; img-src data:; frame-ancestors 'none'")
        .build();
  }

  String render(ExternalTicketDelivery.TicketDocument document) {
    var html = new StringBuilder("""
        <!doctype html><html lang="pl"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Bilety HelloPoland</title></head><body><main>
        <h1>Bilety HelloPoland</h1>
        """);
    html.append("<h2>").append(escape(document.offer())).append("</h2><p>")
        .append(escape(document.variant())).append(" · ")
        .append(DateTimeFormatter.ofPattern("dd.MM.uuuu HH:mm").withZone(ZoneId.of("Europe/Warsaw"))
            .format(document.entry())).append("</p>");
    for (String code : document.codes()) {
      if (document.labels().containsKey(code)) html.append("<p>").append(escape(document.labels().get(code))).append("</p>");
      html.append("<figure><img width=\"240\" height=\"240\" alt=\"Kod QR biletu\" src=\"data:image/png;base64,")
          .append(Base64.getEncoder().encodeToString(TicketQr.png(code))).append("\"><figcaption>")
          .append(escape(code)).append("</figcaption></figure>");
    }
    return html.append("</main></body></html>").toString();
  }

  private String escape(String value) {
    return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;");
  }
}
