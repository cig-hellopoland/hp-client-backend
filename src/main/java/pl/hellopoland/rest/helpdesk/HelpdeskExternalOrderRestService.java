package pl.hellopoland.rest.helpdesk;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import pl.hellopoland.externaltickets.ExternalTicketDelivery;
import pl.hellopoland.externaltickets.ExternalTicketMailer;
import pl.hellopoland.externaltickets.ExternalCheckoutWorker;

@Stateless
@Path("/helpdesk/integrations/external/orders/{hash}")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({"root", "admin", "helpdesk_support"})
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class HelpdeskExternalOrderRestService {
  @Inject
  ExternalTicketDelivery tickets;
  @Inject
  ExternalTicketMailer mailer;
  @Inject
  ExternalCheckoutWorker checkout;

  @GET
  public Response inspect(@PathParam("hash") String hash) {
    return Response.ok(tickets.inspect(hash)).header("Cache-Control", "no-store").build();
  }

  @POST
  @Path("/resend")
  public Response resend(@PathParam("hash") String hash) {
    mailer.resend(hash);
    return Response.noContent().build();
  }

  @POST
  @Path("/reconcile")
  public Response reconcile(@PathParam("hash") String hash) {
    checkout.reconcile(hash);
    return Response.ok(tickets.inspect(hash)).header("Cache-Control", "no-store").build();
  }
}
