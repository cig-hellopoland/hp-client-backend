package pl.hellopoland.rest.market;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import org.junit.Test;
import pl.hellopoland.externaltickets.ExternalTicketDelivery;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

public class ExternalTicketDocumentTest {
  @Test
  public void qrPreservesTheCodeExactlyAndOfferNameIsEscaped() throws Exception {
    String code = "0000123456789012";
    var document = new ExternalTicketDelivery.TicketDocument("<Muzeum>", "Normalny",
        Instant.parse("2027-01-01T10:00:00Z"), List.of(code), java.util.Map.of(code, "Rząd 1, miejsce <2>"));
    String html = new ExternalTicketDocumentRestService().render(document);
    assertTrue(html.contains("&lt;Muzeum&gt;"));
    assertFalse(html.contains("<Muzeum>"));
    assertTrue(html.contains("Rząd 1, miejsce &lt;2&gt;"));
    var data = Pattern.compile("data:image/png;base64,([a-zA-Z0-9+/=]+)").matcher(html);
    assertTrue(data.find());
    var png = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(data.group(1))));
    int width = png.getWidth();
    int height = png.getHeight();
    var pixels = png.getRGB(0, 0, width, height, null, 0, width);
    var image = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(width, height, pixels)));
    assertEquals(code, new QRCodeReader().decode(image).getText());
  }
}
