package pl.hellopoland.purchases;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;

/** Pure payment gate, shared by payment opening and callback verification. */
public final class PurchasePolicy {
  private PurchasePolicy() {}
  // Allow for the Tpay OAuth and transaction calls plus the next status poll.
  static final Duration MIN_OPENING_WINDOW = Duration.ofMinutes(3);

  record Hold(Instant expiresAt, Duration margin) {}

  static Instant cappedDeadline(Instant now, Collection<Hold> holds, Duration window, Instant previous) {
    if (holds.isEmpty() || window.isNegative() || window.isZero()) return null;
    Instant limit = now.plus(window);
    if (previous != null && previous.isBefore(limit)) limit = previous;
    for (Hold hold : holds) {
      if (hold.expiresAt() == null || !hold.expiresAt().isAfter(now) || hold.margin().isNegative()) return null;
      Instant safeUntil = hold.expiresAt().minus(hold.margin());
      if (safeUntil.isBefore(limit)) limit = safeUntil;
    }
    limit = limit.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    return limit.isBefore(now.plus(MIN_OPENING_WINDOW)) ? null : limit;
  }

  public static Instant deadline(Instant now, Collection<Instant> expiries, Duration window, Duration margin) {
    if (expiries.isEmpty() || window.isNegative() || window.isZero() || margin.isNegative()) return null;
    Instant deadline = now.plus(window);
    return expiries.stream().allMatch(expiry -> expiry != null && !expiry.isBefore(deadline.plus(margin)))
        ? deadline : null;
  }
  public static boolean accepted(int total, Integer target, Integer paid, Instant deadline, Instant now) {
    return total > 0 && target != null && target == total && paid != null && paid == total
        && deadline != null && now.isBefore(deadline);
  }
}
