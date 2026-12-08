package pl.hellopoland.purchases;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;

/** Pure payment gate, shared by payment opening and callback verification. */
public final class PurchasePolicy {
  private PurchasePolicy() {}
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
