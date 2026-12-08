package pl.hellopoland.rest.market;

import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import pl.hellopoland.externaltickets.ExternalCheckoutRequest;
import pl.hellopoland.externaltickets.ExternalCheckoutTransactions;
import pl.hellopoland.externaltickets.ExternalOfferOptions;
import pl.hellopoland.rest.dto.OrderIRO;
import pl.hellopoland.service.api.market.OrderServiceMarketAPI;

@Path("/market/orders")
@RequestScoped
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class MarketOrderRestService {

  @Inject
  OrderServiceMarketAPI service;
  @Inject
  ExternalCheckoutTransactions externalCheckout;
  @Inject
  ExternalOfferOptions externalOptions;
  @Inject
  pl.hellopoland.purchases.PurchaseService purchases;

  @GET
  @Path("/external-options/{ticketRef}")
  public Response externalOptions(@PathParam("ticketRef") java.util.UUID ticketRef) {
    return Response.ok(externalOptions.purchaseDetails(ticketRef)).header("Cache-Control", "no-store").build();
  }

  @POST
  public RedirectUrl create(OrderIRO iro) {
    String url = service.create(iro);
    return new RedirectUrl(url);
  }

  public record RedirectUrl(String redirectUrl) {}

  @POST
  @Path("/external")
  public Response createExternal(ExternalCheckoutRequest request) {
    return Response.accepted(externalCheckout.start(request)).header("Cache-Control", "no-store").build();
  }

  @GET
  @Path("/external/{hash}")
  public Response externalStatus(@PathParam("hash") String hash) {
    return Response.ok(externalCheckout.status(hash)).header("Cache-Control", "no-store").build();
  }

  @GET
  @Path("/status/{hash}")
  public Response checkStatus(@PathParam("hash") String hash) {
    var purchase = purchases.status(hash);
    if (purchase != null) {
      String state = purchase.checkoutStatus().equals("ISSUED") ? "CONFIRMED"
          : purchase.checkoutStatus().equals("REVIEW") ? "PROBLEM" : "NEW";
      return Response.ok(java.util.Map.of("order_status", state, "sharedPurchase", purchase))
          .header("Cache-Control", "no-store").build();
    }
    var response = Json.createObjectBuilder().add("order_status", service.checkStatus(hash).name());
    String external = externalCheckout.statusIfExternal(hash);
    if (external != null) {
      response.add("externalCheckoutStatus", external);
    }
    return Response.ok(response.build()).header("Cache-Control", "no-store").build();
  }

  @POST
  @Path("/{hash}/ackPayment")
  @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
  @Produces(MediaType.TEXT_PLAIN)
  public Response ackPayment(@PathParam("hash") String hash, @HeaderParam("x-jws-signature") String jws, String ack) {
    boolean accepted = service.ack(hash, ack, jws);
    return Response.status(accepted ? Response.Status.OK : Response.Status.INTERNAL_SERVER_ERROR)
        .type(MediaType.TEXT_PLAIN)
        .entity(accepted ? "TRUE" : "FALSE")
        .build();
  }

}
