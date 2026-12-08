package pl.hellopoland.purchases;

import java.util.UUID;
import pl.hellopoland.rest.dto.OrderIRO;

public class PurchaseRequest extends OrderIRO {
  public UUID requestKey;
  public boolean acceptsTerms;
}
