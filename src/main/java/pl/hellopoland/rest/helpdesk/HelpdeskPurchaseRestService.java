package pl.hellopoland.rest.helpdesk;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.*;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import pl.hellopoland.purchases.PurchaseService;
import pl.hellopoland.exception.notfound.ResourceNotFoundException;

@Stateless
@Path("/helpdesk/purchases/{hash}")
@RolesAllowed({"root", "admin", "helpdesk_support"})
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
@Produces(MediaType.APPLICATION_JSON)
public class HelpdeskPurchaseRestService {
  @Inject PurchaseService purchases;
  @Inject pl.hellopoland.purchases.PurchaseTransactions transactions;

  @GET
  public Response inspect(@PathParam("hash") String hash) {
    var purchase = purchases.status(hash);
    if (purchase == null) throw new ResourceNotFoundException();
    return Response.ok(purchase).header("Cache-Control", "no-store").build();
  }

  @POST @Path("/refresh")
  public Response refresh(@PathParam("hash") String hash) {
    // Aggregate committed child states only; never reserve, charge or settle again.
    return Response.ok(transactions.refreshFulfilment(hash)).header("Cache-Control", "no-store").build();
  }
}
