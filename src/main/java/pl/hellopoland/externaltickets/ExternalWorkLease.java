package pl.hellopoland.externaltickets;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Time token shared by separately committed external-ticket worker stages. */
final class ExternalWorkLease {
  private ExternalWorkLease() {}

  static Instant until(Instant now, Duration duration) {
    // PostgreSQL timestamptz stores microseconds. The detached worker must carry
    // exactly the same token that the next transaction reads from the database.
    return now.plus(duration).truncatedTo(ChronoUnit.MICROS);
  }
}
