package pl.hellopoland.rest.dto;

import pl.hellopoland.bo.OrderEntry;

import java.util.List;

public class OrderEntryORO extends OrderEntryOnListingORO {

  public List<String> numbers;
  public java.util.Map<String, String> ticketLabels = java.util.Map.of();

  public OrderEntryORO(OrderEntry oe) {
    super(oe);
    this.numbers = oe.getNumbers();
  }

}
