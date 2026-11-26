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
import pl.hellopoland.externaltickets.ExternalRefundTransactions;
import pl.hellopoland.externaltickets.ExternalRefundWorker;
import pl.hellopoland.externaltickets.ExternalRefundMailer;
import jakarta.ws.rs.Consumes;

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
  @Inject ExternalRefundTransactions refunds;
  @Inject ExternalRefundWorker refundWorker;
  @Inject ExternalRefundMailer refundMailer;

  @GET
  @Path("/tickets")
  public Response tickets(@PathParam("hash") String hash) {
    return Response.ok(refunds.tickets(hash)).header("Cache-Control", "no-store").build();
  }

  @POST
  @Path("/tickets/{ticketRef}/refund")
  @Consumes(MediaType.APPLICATION_JSON)
  public Response refund(@PathParam("hash") String hash, @PathParam("ticketRef") String ticketRef, RefundRequest request) {
    if (request == null) throw new pl.hellopoland.exception.conflict.ConflictingException("Podaj uzasadnienie zwrotu.");
    return Response.accepted(java.util.Map.of("refundId", refunds.request(hash, ticketRef, request.note))).build();
  }

  @POST
  @Path("/refunds/{id}/check")
  @Consumes(MediaType.APPLICATION_JSON)
  public Response checkRefund(@PathParam("hash") String hash, @PathParam("id") java.util.UUID id, RefundRequest request) {
    refundWorker.check(hash, id, request == null ? null : request.paymentReference);
    return tickets(hash);
  }

  public static class RefundRequest {
    public String note;
    public String paymentReference;
    public String requestKey;
  }

  @POST
  @Path("/refunds/{id}/mail")
  @Consumes(MediaType.APPLICATION_JSON)
  public Response refundMail(@PathParam("hash") String hash, @PathParam("id") java.util.UUID id, RefundRequest request) {
    refundMailer.resend(hash, id, request == null ? null : request.requestKey);
    return tickets(hash);
  }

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
