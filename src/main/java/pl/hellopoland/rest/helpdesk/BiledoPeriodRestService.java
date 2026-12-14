package pl.hellopoland.rest.helpdesk;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.*;
import jakarta.inject.Inject;
import jakarta.json.*;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import java.util.UUID;
import java.util.function.Supplier;
import pl.hellopoland.biledo.BiledoCatalogClient;
import pl.hellopoland.externaltickets.PeriodJobs;
import pl.hellopoland.exception.conflict.ConflictingException;

@Stateless
@Path("/helpdesk/integrations/biledo/periods")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({"root","admin"})
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class BiledoPeriodRestService {
  @Inject PeriodJobs jobs;

  @GET public Response index() { return reply(jobs::index); }
  @GET @Path("/{id}")
  public Response state(@PathParam("id") UUID id) { return reply(()->jobs.get(id,false).view()); }
  @POST @Consumes(MediaType.APPLICATION_JSON)
  public Response preview(JsonObject request) { return reply(()->jobs.preview(request).view()); }
  @POST @Path("/{id}/{action}") @Consumes(MediaType.APPLICATION_JSON)
  public Response command(@PathParam("id") UUID id,@PathParam("action") String action,JsonObject request) {
    return reply(()->jobs.command(id,action,request).view());
  }

  private Response reply(Supplier<JsonObject> operation) {
    try { return Response.ok(operation.get()).header("Cache-Control","no-store").build(); }
    catch (ConflictingException e) { return error(409,e.getMessage()); }
    catch (BiledoCatalogClient.CatalogUnavailable e) { return error(e.status(),e.getMessage()); }
    catch (IllegalArgumentException | java.time.DateTimeException | ArithmeticException | ClassCastException |
           java.util.NoSuchElementException | NullPointerException e) {
      return error(400,"Sprawdź obiekt, okres, wybrane oferty i ceny.");
    }
  }

  private Response error(int status,String text) {
    return Response.status(status).entity(Json.createObjectBuilder().add("message",text).build()).build();
  }
}
