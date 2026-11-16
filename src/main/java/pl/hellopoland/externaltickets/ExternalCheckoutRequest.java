package pl.hellopoland.externaltickets;

import pl.hellopoland.bo.OrderDetails;

import java.util.UUID;

public class ExternalCheckoutRequest {
  public UUID ticketRef;
  public UUID requestKey;
  public int quantity;
  public int priceMinor;
  public boolean acceptsTerms;
  public OrderDetails details;
}
