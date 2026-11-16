package pl.hellopoland.externaltickets;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import pl.hellopoland.bo.TicketProvider;

import java.util.Optional;

@ApplicationScoped
public class ExternalTicketAdapters {
  @Inject
  Instance<ExternalTicketAdapter> adapters;

  Optional<ExternalTicketAdapter> find(String providerCode) {
    if (providerCode == null || TicketProvider.HELLOTICKET.equals(providerCode)) {
      return Optional.empty();
    }
    ExternalTicketAdapter match = null;
    for (ExternalTicketAdapter adapter : adapters) {
      if (providerCode.equals(adapter.providerCode())) {
        if (match != null) {
          throw new IllegalStateException("More than one adapter registered for " + providerCode);
        }
        match = adapter;
      }
    }
    return Optional.ofNullable(match);
  }
}
