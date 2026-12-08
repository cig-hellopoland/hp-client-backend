package pl.hellopoland.rest.dto;

import pl.hellopoland.bo.OrderDetails;

import java.util.Date;
import java.util.List;

public class OrderIRO {

  public List<OrderEntryIRO> entries;
  public OrderDetails details;
  public String promotionReservationToken;

  public static class OrderEntryIRO {
    public Long id;
    public String ticketRef;
    public Date date;
    public Integer quantity;
    public String partnerAffiliateCode;
    public Integer price;
    public java.util.List<String> selectedPlaces;
    public java.util.Map<String, String> acceptedRegulations;
  }
}
