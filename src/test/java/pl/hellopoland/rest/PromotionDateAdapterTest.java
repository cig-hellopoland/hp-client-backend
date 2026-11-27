package pl.hellopoland.rest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.Test;

public class PromotionDateAdapterTest {

  private final PromotionDateAdapter adapter = new PromotionDateAdapter();

  @Test
  public void honorsUtcAndAnExplicitSeasonalOffset() {
    assertEquals(Instant.parse("2026-11-20T11:00:00Z"),
        adapter.adaptFromJson("2026-11-20T11:00:00.000Z").toInstant());
    assertEquals(Instant.parse("2026-07-10T10:00:00Z"),
        adapter.adaptFromJson("2026-07-10T12:00:00+02:00").toInstant());
  }

  @Test
  public void keepsBothOccurrencesOfTheAutumnHourDistinctInTheApi() {
    assertEquals("2026-10-25T00:30:00Z",
        adapter.adaptToJson(adapter.adaptFromJson("2026-10-25T02:30:00+02:00")));
    assertEquals("2026-10-25T01:30:00Z",
        adapter.adaptToJson(adapter.adaptFromJson("2026-10-25T02:30:00+01:00")));
  }

  @Test
  public void preservesTheLegacyMeaningOfDatesWithoutAnOffset() {
    var legacyInstant = LocalDateTime.of(2026, 11, 20, 12, 34)
        .atZone(ZoneId.systemDefault()).toInstant();
    assertEquals(legacyInstant, adapter.adaptFromJson("2026-11-20T12:34:56").toInstant());
    assertNull(adapter.adaptFromJson(""));
  }
}
