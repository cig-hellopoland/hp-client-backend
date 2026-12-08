package pl.hellopoland.rest.market;

import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import pl.hellopoland.purchases.*;
import pl.hellopoland.exception.notfound.ResourceNotFoundException;

@Path("/market/purchases")
@RequestScoped
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class MarketPurchaseRestService {
  @Inject PurchaseService purchases;

  @POST
  public Response start(PurchaseRequest request) {
    return Response.accepted(purchases.start(request)).header("Cache-Control", "no-store").build();
  }

  @GET @Path("/{hash}")
  public Response status(@PathParam("hash") String hash) {
    var view = purchases.status(hash);
    if (view == null) throw new ResourceNotFoundException();
    return Response.ok(view).header("Cache-Control", "no-store").build();
  }

  @POST @Path("/{hash}/ackPayment")
  @Consumes(MediaType.APPLICATION_FORM_URLENCODED) @Produces(MediaType.TEXT_PLAIN)
  public Response ack(@PathParam("hash") String hash, @HeaderParam("x-jws-signature") String signature, String body) {
    boolean accepted = purchases.ack(hash, body, signature);
    return Response.status(accepted ? 200 : 500).type(MediaType.TEXT_PLAIN).entity(accepted ? "TRUE" : "FALSE").build();
  }
}
