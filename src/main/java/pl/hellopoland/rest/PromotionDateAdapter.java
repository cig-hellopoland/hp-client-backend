package pl.hellopoland.rest;

import jakarta.json.bind.adapter.JsonbAdapter;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Date;

public class PromotionDateAdapter implements JsonbAdapter<Date, String> {

  @Override
  public String adaptToJson(Date date) {
    return date.toInstant().toString();
  }

  @Override
  public Date adaptFromJson(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return Date.from(OffsetDateTime.parse(value).toInstant());
    } catch (DateTimeParseException e) {
      // Older clients can still submit a local date in the server's time zone.
      return Date.from(LocalDateTime.parse(value).truncatedTo(ChronoUnit.MINUTES)
          .atZone(ZoneId.systemDefault()).withLaterOffsetAtOverlap().toInstant());
    }
  }
}
