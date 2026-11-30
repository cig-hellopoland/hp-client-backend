package pl.hellopoland.externaltickets;

import org.apache.commons.lang3.StringEscapeUtils;
import pl.hellopoland.exception.conflict.ConflictingException;

/** Supplier descriptions are text, not executable HTML in the HP public templates. */
public final class ExternalCatalogContent {
  private ExternalCatalogContent() {}

  public static String description(String source) {
    if (source == null || source.isBlank()) return null;
    String value = StringEscapeUtils.escapeHtml4(source.strip().replace("\r\n", "\n").replace('\r', '\n'))
        .replace("\n", "<br>");
    if (value.length() > 2500) throw new ConflictingException(
        "Opis dostawcy przekracza limit 2500 znaków HP. Skróć opis u dostawcy lub wybierz istniejący rekord HP.");
    return value;
  }
}
