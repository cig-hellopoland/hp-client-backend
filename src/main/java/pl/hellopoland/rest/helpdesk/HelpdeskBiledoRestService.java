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
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import pl.hellopoland.biledo.BiledoCatalogClient;
import pl.hellopoland.biledo.BiledoTicketAdapter;
import pl.hellopoland.externaltickets.ExternalOfferDrafts;
import pl.hellopoland.externaltickets.ExternalCatalogLinks;
import pl.hellopoland.externaltickets.ExternalCatalogConflicts;
import pl.hellopoland.externaltickets.ExternalTicketSelection;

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
  @Inject
  private ExternalCatalogLinks links;
  @Inject private ExternalCatalogConflicts conflicts;
  @Inject private pl.hellopoland.externaltickets.ExternalOfferCatalog offerCatalog;
  @Inject private pl.hellopoland.externaltickets.ExternalCatalogStatus catalogStatus;

  @GET
  @Path("/partners/{partner}/matches")
  @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
  public Response partnerMatches(@PathParam("partner") UUID partner, @QueryParam("email") String email, @QueryParam("search") String search) {
    try {
      var source = catalog.catalogRecord(partner, catalog::partners);
      if (source.isEmpty()) return error(404, "Instytucja Biledo jest niedostępna.");
      return Response.ok(conflicts.partners(adapter.providerCode(), catalog.environment(), partner.toString(),
          source.get().getString("name", ""), email, search)).header("Cache-Control", "no-store").build();
    } catch (BiledoCatalogClient.CatalogUnavailable exception) { return error(exception.status(), exception.getMessage()); }
  }

  @GET
  @Path("/partners/{partner}/venues/{venue}/matches")
  @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
  public Response venueMatches(@PathParam("partner") UUID partner, @PathParam("venue") UUID venue, @QueryParam("search") String search) {
    try {
      var found = catalog.catalogRecord(venue, page -> catalog.venues(partner, page));
      if (found.isEmpty()) return error(404, "Miejsce nie należy do wybranego partnera Biledo.");
      var source = found.get();
      return Response.ok(conflicts.venues(adapter.providerCode(), catalog.environment(), partner.toString(), venue.toString(),
          source.getString("name", ""), source.getString("city", null), source.getString("address", null), search))
          .header("Cache-Control", "no-store").build();
    } catch (BiledoCatalogClient.CatalogUnavailable exception) { return error(exception.status(), exception.getMessage()); }
  }

  @GET
  @Path("/offers/matches")
  public Response offerMatches(@QueryParam("sightId") long sightId, @QueryParam("name") String name,
      @QueryParam("partner") UUID partner, @QueryParam("event") UUID event, @QueryParam("venue") UUID venue,
      @QueryParam("search") String search) {
    if (sightId <= 0 || name == null || name.isBlank() || name.length() > 255 || partner == null || event == null) {
      return error(400, "Wybierz obiekt HP i podaj nazwę oferty.");
    }
    // Only the catalogue identity is needed for a read-only duplicate review.
    var selection = new ExternalTicketSelection(adapter.providerCode(), catalog.environment(), partner.toString(), event.toString(),
        venue == null ? null : venue.toString(), null, null, null, null);
    return Response.ok(conflicts.offers(sightId, name.strip(), selection, search)).header("Cache-Control", "no-store").build();
  }

  @GET
  @Path("/partners")
  @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
  public Response partners(@DefaultValue("1") @QueryParam("page") int page) {
    return read(page, () -> catalogStatus.annotate(catalog.partners(page), "partners",
        adapter.providerCode(), catalog.environment(), null));
  }

  @GET
  @Path("/partners/{partner}/venues")
  @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
  public Response venues(@PathParam("partner") UUID partner,
      @DefaultValue("1") @QueryParam("page") int page) {
    return read(page, () -> catalogStatus.annotate(catalog.venues(partner, page), "venues",
        adapter.providerCode(), catalog.environment(), partner.toString()));
  }

  @GET
  @Path("/partners/{partner}/events")
  @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
  public Response events(@PathParam("partner") UUID partner,
      @DefaultValue("1") @QueryParam("page") int page) {
    return read(page, () -> catalogStatus.annotate(catalog.events(partner, page), "offers",
        adapter.providerCode(), catalog.environment(), partner.toString()));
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
  @Path("/partners/{partner}/link")
  @Consumes(MediaType.APPLICATION_JSON)
  @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
  public Response linkPartner(@PathParam("partner") UUID partner, LinkRequest request) {
    if (request == null) return error(400, "Podaj dane partnera.");
    try {
      var source = catalog.catalogRecord(partner, catalog::partners);
      if (source.isEmpty()) return error(404, "Instytucja Biledo jest niedostępna.");
      return Response.ok(links.partner(adapter.providerCode(), catalog.environment(), partner.toString(),
          request.hpId, source.get().getString("name", ""), request.email, request.reviewToken)).build();
    } catch (BiledoCatalogClient.CatalogUnavailable exception) {
      return error(exception.status(), exception.getMessage());
    }
  }

  @POST
  @Path("/partners/{partner}/venues/{venue}/link")
  @Consumes(MediaType.APPLICATION_JSON)
  @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
  public Response linkVenue(@PathParam("partner") UUID partner, @PathParam("venue") UUID venue, LinkRequest request) {
    if (request == null) return error(400, "Podaj dane obiektu.");
    try {
      var found = catalog.catalogRecord(venue, page -> catalog.venues(partner, page));
      if (found.isEmpty()) return error(404, "Miejsce nie należy do wybranego partnera Biledo.");
      var source = found.get();
      return Response.ok(links.venue(adapter.providerCode(), catalog.environment(), partner.toString(),
          venue.toString(), request.hpId, source.getString("name", ""), source.getString("city", null),
          source.getString("address", null), source.getString("desc", null), request.reviewToken)).build();
    } catch (BiledoCatalogClient.CatalogUnavailable exception) {
      return error(exception.status(), exception.getMessage());
    }
  }

  @PUT
  @Path("/offers/{id}/variants/{ref}")
  @Consumes(MediaType.APPLICATION_JSON)
  public Response updateVariant(@PathParam("id") long id, @PathParam("ref") UUID ref, VariantRequest request) {
    if (request == null) return error(400, "Podaj dane wariantu.");
    return Response.ok(drafts.update(id, ref, request.retailPriceMinor, request.enabled,
        adapter.providerCode())).build();
  }

  @GET
  @Path("/offers/{id}/variants/{ref}")
  public Response inspectVariant(@PathParam("id") long id, @PathParam("ref") UUID ref) {
    return Response.ok(drafts.inspect(id, ref, adapter.providerCode())).header("Cache-Control", "no-store").build();
  }

  @GET
  @Path("/offers/{id}/variants")
  public Response variants(@PathParam("id") long id) {
    return Response.ok(drafts.variants(id, adapter.providerCode())).header("Cache-Control", "no-store").build();
  }

  @PUT
  @Path("/offers/{id}/publication")
  @Consumes(MediaType.APPLICATION_JSON)
  public Response publish(@PathParam("id") long id, PublicationRequest request) {
    if (request == null) return error(400, "Podaj stan publikacji.");
    return Response.ok(Json.createObjectBuilder().add("published",
        drafts.publish(id, adapter.providerCode(), request.published)).build()).build();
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
      var variant = adapter.draftVariant(request.partner, request.event, request.term, request.variant,
          request.placeGroup, request.place);
      if (variant.isEmpty()) {
        return error(409, "Wybierz grupę lub miejsce zgodne z wariantem i terminem Biledo.");
      }
      var item = variant.get();
      if (item.name().length() > 255) {
        return error(409, "Nazwa wariantu Biledo przekracza limit HP.");
      }
      links.assertTarget(adapter.providerCode(), catalog.environment(), request.partner.toString(),
          item.selection().venueRef(), request.sightId);
      var result = drafts.addVariant(request.sightId, request.offerId, request.offerName.strip(),
          request.retailPriceMinor, item.selection(), item.name(), request.reviewToken,
          request.offerId == null ? catalog.eventDescription(request.partner, request.event) : null);
      return Response.status(result.createdVariant() ? 201 : 200).entity(result)
          .header("Cache-Control", "no-store").build();
    } catch (BiledoCatalogClient.CatalogUnavailable exception) {
      return error(exception.status(), exception.getMessage());
    }
  }

  @POST
  @Path("/offers/draft")
  @Consumes(MediaType.APPLICATION_JSON)
  @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
  public Response createCatalogOffer(CatalogOfferRequest request) {
    if (request == null || request.sightId <= 0 || request.partner == null || request.event == null
        || request.venue == null || request.offerName == null || request.offerName.isBlank()
        || request.offerName.strip().length() > 255) return error(400, "Podaj partnera, obiekt i nazwę oferty.");
    try {
      var venue = catalog.catalogRecord(request.venue, page -> catalog.venues(request.partner, page));
      if (venue.isEmpty()) return error(409, "Miejsce nie należy do wybranego partnera Biledo.");
      var description = catalog.eventDescription(request.partner, request.event);
      links.requireLinkedTarget(adapter.providerCode(), catalog.environment(), request.partner.toString(),
          request.venue.toString(), request.sightId);
      var source = new ExternalTicketSelection(adapter.providerCode(), catalog.environment(),
          request.partner.toString(), request.event.toString(), request.venue.toString(), null, null, null, null);
      return Response.ok(offerCatalog.ensure(request.sightId, request.offerId, request.offerName,
          source, description, request.reviewToken)).header("Cache-Control", "no-store").build();
    } catch (BiledoCatalogClient.CatalogUnavailable exception) { return error(exception.status(), exception.getMessage()); }
  }

  public static class CatalogOfferRequest {
    public long sightId;
    public Long offerId;
    public UUID partner;
    public UUID event;
    public UUID venue;
    public String offerName;
    public String reviewToken;
  }

  public static class DraftRequest {
    public long sightId;
    public Long offerId;
    public UUID partner;
    public UUID event;
    public UUID term;
    public UUID variant;
    public UUID placeGroup;
    public UUID place;
    public String reviewToken;
    public String offerName;
    public int retailPriceMinor;
  }

  public static class LinkRequest {
    public Long hpId;
    public String email;
    public String reviewToken;
  }

  public static class VariantRequest {
    public int retailPriceMinor;
    public boolean enabled;
  }

  public static class PublicationRequest {
    public boolean published;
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
