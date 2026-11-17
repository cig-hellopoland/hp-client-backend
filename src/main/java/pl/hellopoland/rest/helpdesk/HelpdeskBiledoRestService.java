package pl.hellopoland.rest.helpdesk;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import pl.hellopoland.biledo.BiledoCatalogClient;
import pl.hellopoland.biledo.BiledoTicketAdapter;
import pl.hellopoland.externaltickets.ExternalOfferDrafts;

import java.util.UUID;
import java.util.function.Supplier;

@Stateless
@Path("/helpdesk/integrations/biledo")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({"root", "admin"})
public class HelpdeskBiledoRestService {
  @Inject
  private BiledoCatalogClient catalog;
  @Inject
  private BiledoTicketAdapter adapter;
  @Inject
  private ExternalOfferDrafts drafts;

  @GET
  @Path("/partners")
  public Response partners(@DefaultValue("1") @QueryParam("page") int page) {
    return read(page, () -> catalog.partners(page));
  }

  @GET
  @Path("/partners/{partner}/venues")
  public Response venues(@PathParam("partner") UUID partner,
      @DefaultValue("1") @QueryParam("page") int page) {
    return read(page, () -> catalog.venues(partner, page));
  }

  @GET
  @Path("/partners/{partner}/events")
  public Response events(@PathParam("partner") UUID partner,
      @DefaultValue("1") @QueryParam("page") int page) {
    return read(page, () -> catalog.events(partner, page));
  }

  @GET
  @Path("/partners/{partner}/events/{event}/terms")
  public Response terms(@PathParam("partner") UUID partner, @PathParam("event") UUID event,
      @DefaultValue("1") @QueryParam("page") int page) {
    return read(page, () -> catalog.terms(partner, event, page));
  }

  @GET
  @Path("/terms/{term}/prices")
  public Response prices(@PathParam("term") UUID term) {
    return read(1, () -> catalog.prices(term));
  }

  @POST
  @Path("/drafts")
  @Consumes(MediaType.APPLICATION_JSON)
  @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
  public Response createDraft(DraftRequest request) {
    if (request == null || request.sightId <= 0 || request.partner == null || request.event == null
        || request.term == null || request.variant == null || request.retailPriceMinor <= 0
        || request.offerName == null || request.offerName.isBlank() || request.offerName.strip().length() > 255) {
      return error(400, "Podaj obiekt HP, nazwę oferty, wariant i dodatnią cenę detaliczną.");
    }
    try {
      var variant = adapter.draftVariant(request.partner, request.event, request.term, request.variant);
      if (variant.isEmpty()) {
        return error(409, "Wariant nie pasuje do wybranego terminu lub zakresu pilotażu Biledo.");
      }
      var item = variant.get();
      if (item.name().length() > 255) {
        return error(409, "Nazwa wariantu Biledo przekracza limit HP.");
      }
      var result = drafts.addVariant(request.sightId, request.offerName.strip(),
          request.retailPriceMinor, item.selection(), item.name());
      return Response.status(result.createdVariant() ? 201 : 200).entity(result)
          .header("Cache-Control", "no-store").build();
    } catch (BiledoCatalogClient.CatalogUnavailable exception) {
      return error(exception.status(), exception.getMessage());
    }
  }

  public static class DraftRequest {
    public long sightId;
    public UUID partner;
    public UUID event;
    public UUID term;
    public UUID variant;
    public String offerName;
    public int retailPriceMinor;
  }

  private Response read(int page, Supplier<JsonObject> load) {
    if (page < 1) {
      return error(400, "Numer strony musi być większy od zera.");
    }
    try {
      return Response.ok(load.get()).header("Cache-Control", "no-store").build();
    } catch (BiledoCatalogClient.CatalogUnavailable exception) {
      return error(exception.status(), exception.getMessage());
    }
  }

  private Response error(int status, String message) {
    return Response.status(status).header("Cache-Control", "no-store")
        .entity(Json.createObjectBuilder().add("message", message).build()).build();
  }
}
