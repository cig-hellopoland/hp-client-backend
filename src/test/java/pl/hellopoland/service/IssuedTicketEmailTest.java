package pl.hellopoland.service;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import jakarta.mail.*;
import jakarta.mail.internet.MimeMessage;
import org.junit.Test;
import pl.hellopoland.externaltickets.ExternalTicketDelivery.Delivery;
import pl.hellopoland.externaltickets.ExternalTicketDelivery.TicketDocument;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.*;

import static org.junit.Assert.*;

public class IssuedTicketEmailTest {
  private static final String LINK = "https://example.invalid/tickets/demo";
  private Delivery order(List<String> codes, boolean sandbox) {
    var document = new TicketDocument("Muzeum <test> & galeria", "Normalny", Instant.parse("2026-12-19T09:00:00Z"),
        codes, Map.of("000123456", "Rząd 1, miejsce <2>"));
    return new Delivery(123, "test@example.invalid", LINK, "Jan <Test>", sandbox ? "ABC-123" : null,
        1400, sandbox, document);
  }

  private Multipart roundTrip(Delivery delivery) throws Exception {
    var session = Session.getInstance(new Properties());
    var message = new MimeMessage(session);
    message.setContent(IssuedTicketEmail.content(delivery));
    var buffer = new ByteArrayOutputStream();
    message.writeTo(buffer);
    var copy = new MimeMessage(session, new ByteArrayInputStream(buffer.toByteArray()));
    assertTrue(copy.isMimeType("multipart/alternative"));
    return (Multipart) copy.getContent();
  }

  @Test public void decodesEveryInlineQrAfterMIMEEncoding() throws Exception {
    var codes = List.of("000123456", "Zażółć-00123");
    var alternatives = roundTrip(order(codes, true));
    assertEquals(2, alternatives.getCount());
    assertTrue(alternatives.getBodyPart(0).isMimeType("text/plain"));
    var plain = (String) alternatives.getBodyPart(0).getContent();
    assertTrue(plain.contains(LINK));
    assertTrue(alternatives.getBodyPart(1).isMimeType("multipart/related"));
    var related = (Multipart) alternatives.getBodyPart(1).getContent();
    assertEquals(3, related.getCount());
    assertTrue(related.getBodyPart(0).isMimeType("text/html"));
    String html = (String) related.getBodyPart(0).getContent();
    for (String expected : List.of("Jan &lt;Test&gt;", "Muzeum &lt;test&gt; &amp; galeria", "sobota, 19.12.2026, 10:00",
        "ABC-123", "14,00 PLN", "Normalny", "Bilet testowy", LINK)) assertTrue(expected, html.contains(expected));
    assertFalse(html.contains("<test>"));
    assertFalse(html.contains("data:image"));
    assertEquals(1, html.split("Rząd 1, miejsce &lt;2&gt;", -1).length - 1);
    var ids = new HashSet<String>();
    for (int i = 0; i < codes.size(); i++) {
      var part = related.getBodyPart(i + 1);
      assertTrue(part.isMimeType("image/png"));
      assertEquals(Part.INLINE, part.getDisposition());
      String id = part.getHeader("Content-ID")[0];
      assertTrue(ids.add(id));
      assertTrue(html.contains("src=\"cid:" + id.substring(1, id.length()-1) + "\""));
      var png = ImageIO.read(part.getInputStream());
      int w = png.getWidth(), h = png.getHeight();
      var pixels = png.getRGB(0, 0, w, h, null, 0, w);
      var image = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(w, h, pixels)));
      assertEquals(codes.get(i), new QRCodeReader().decode(image).getText());
      assertTrue(plain.contains(codes.get(i)));
      assertTrue(html.contains(codes.get(i)));
    }
  }

  @Test public void onlyActiveCodesAndNoTestMarkOutsideSandbox() throws Exception {
    var delivery = order(List.of("remaining"), false);
    assertEquals("Hello! Poland – Bilety", IssuedTicketEmail.sender(delivery));
    var rich = (Multipart) roundTrip(delivery).getBodyPart(1).getContent();
    assertEquals(2, rich.getCount());
    String html = (String) rich.getBodyPart(0).getContent();
    assertTrue(html.contains("Numer zamówienia"));
    assertTrue(html.contains("remaining"));
    assertFalse(html.contains("000123456"));
    assertFalse(html.contains("Rząd 1"));
    assertFalse(html.contains("Bilet testowy"));
  }

  @Test(expected = MessagingException.class)
  public void doesNotSendAnEmptyTicket() throws Exception {
    IssuedTicketEmail.content(order(List.of(), true));
  }
}
