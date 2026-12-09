package pl.hellopoland.rest.dto;

import java.util.Date;

/** Purchase-level fields repeat on detail rows; aggregate money must be counted once per purchaseKey. */
public class SalesPurchaseFields {
  public String purchaseKey;
  public String purchaseType;
  public String purchaseHash;
  public String purchaseState;
  public Integer purchaseTotalMinor;
  public Integer purchasePaidMinor;
  public Date purchasePaidAt;
  public String paymentState;
  public String paymentScope;
}
