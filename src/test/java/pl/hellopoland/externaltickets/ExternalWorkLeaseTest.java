package pl.hellopoland.externaltickets;

import org.junit.Test;
import java.time.Duration;
import java.time.Instant;
import static org.junit.Assert.*;

public class ExternalWorkLeaseTest {
  @Test
  public void leaseTokenIsExactlyRepresentableByPostgresTimestamp() {
    for (String value : new String[]{"2026-12-03T12:42:50.123456789Z",
        "2026-12-03T12:42:50.999999999Z", "2026-12-03T12:42:50.000000001Z"}) {
      var now = Instant.parse(value);
      var expiry = ExternalWorkLease.until(now, Duration.ofMinutes(2));
      assertEquals("Lease must not contain fractions PostgreSQL cannot retain", 0, expiry.getNano() % 1000);
      assertTrue(expiry.isAfter(now));
      assertTrue(Duration.between(now, expiry).minusMinutes(2).abs().toNanos() < 1000);
    }
  }

  @Test
  public void separateLeasesRemainSeparateTokens() {
    var now = Instant.parse("2026-12-03T12:42:50.123456789Z");
    assertNotEquals(ExternalWorkLease.until(now, Duration.ofMinutes(2)),
        ExternalWorkLease.until(now.plusSeconds(10), Duration.ofMinutes(2)));
  }
}
