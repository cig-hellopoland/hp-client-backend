package pl.hellopoland.externaltickets;

import jakarta.ejb.Schedule;
import jakarta.ejb.Singleton;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.inject.Inject;

import java.time.Instant;
import java.util.stream.Collectors;

@Singleton
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class ExternalOfferSync {
  private static final System.Logger LOG = System.getLogger(ExternalOfferSync.class.getName());

  @Inject
  ExternalOfferOptions options;
  @Inject
  ExternalTicketAdapters adapters;

  @Schedule(hour = "*", minute = "*/5", persistent = false)
  public void refresh() {
    options.clearOffersWithoutCurrentOptions();
    var offers = options.syncCandidates().stream().collect(Collectors.groupingBy(option -> option.offerId));
    for (var entry : offers.entrySet()) {
      var variants = entry.getValue();
      String provider = variants.getFirst().selection.providerCode;
      boolean available = false;
      for (var variant : variants) {
        String state = availability(variant);
        options.recordSync(variant, state);
        if ("AVAILABLE".equals(state)) available = true;
      }
      options.updateAvailability(entry.getKey(), provider, available);
    }
  }

  String availability(ExternalTicketOption option) {
    var selection = option.selection;
    if (!option.enabled) return "DISABLED";
    if (!selection.entryAt.isAfter(Instant.now())) return "EXPIRED";
    try {
      return adapters.find(selection.providerCode).filter(adapter -> adapter.canSell(selection.environment))
          .map(adapter -> adapter.isAvailable(selection) ? "AVAILABLE" : "UNAVAILABLE")
          .orElse("PROVIDER_DISABLED");
    } catch (RuntimeException exception) {
      LOG.log(System.Logger.Level.WARNING, "External offer {0} unavailable ({1})",
          option.offerId, exception.getClass().getSimpleName());
      return "ERROR";
    }
  }
}
