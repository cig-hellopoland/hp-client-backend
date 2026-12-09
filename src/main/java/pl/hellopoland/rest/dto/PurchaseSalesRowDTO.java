package pl.hellopoland.rest.dto;

import java.util.Date;
import pl.hellopoland.dto.SalesRowDTO;

/** Preserve the partner API's existing order row; add explicit purchase identity for new clients. */
public class PurchaseSalesRowDTO extends SalesRowDTO {
  public SalesPurchaseFields purchase;
  public PurchaseSalesRowDTO(Long id,Date date,Date eventDate,String name,String email,
      String status,String hash,String event,String sight,SalesPurchaseFields purchase) {
    super(id,date,eventDate,name,email,status,hash,event,sight);
    this.purchase=purchase;
  }
}
