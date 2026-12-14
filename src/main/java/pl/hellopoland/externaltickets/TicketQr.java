package pl.hellopoland.externaltickets;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.qrcode.QRCodeWriter;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;

/** The e-mail and printable document must carry the same provider access code. */
public final class TicketQr {
  private TicketQr() {}

  public static byte[] png(String code) {
    try {
      Map<EncodeHintType, String> hints = code.chars().allMatch(c -> c < 128)
          ? Map.of() : Map.of(EncodeHintType.CHARACTER_SET, "UTF-8");
      var matrix = new QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 240, 240, hints);
      var image = new BufferedImage(matrix.getWidth(), matrix.getHeight(), BufferedImage.TYPE_INT_RGB);
      for (int y = 0; y < matrix.getHeight(); y++) {
        for (int x = 0; x < matrix.getWidth(); x++) {
          image.setRGB(x, y, matrix.get(x, y) ? 0x000000 : 0xffffff);
        }
      }
      var bytes = new ByteArrayOutputStream();
      if (!ImageIO.write(image, "png", bytes)) throw new IOException("Missing PNG encoder");
      return bytes.toByteArray();
    } catch (WriterException | IOException failure) {
      throw new IllegalStateException("Unable to render issued ticket", failure);
    }
  }
}
