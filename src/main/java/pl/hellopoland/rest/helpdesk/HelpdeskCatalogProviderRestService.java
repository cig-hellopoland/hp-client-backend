package pl.hellopoland.rest.helpdesk;

import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import pl.hellopoland.service.CatalogProviderInfoService;
import java.util.List;

@RequestScoped
@Path("/helpdesk/catalog/providers")
@Produces(MediaType.APPLICATION_JSON)
public class HelpdeskCatalogProviderRestService {
  @Inject
  CatalogProviderInfoService service;

  @GET
  @Path("/{kind}")
  public List<CatalogProviderInfoService.Item> list(@PathParam("kind") String kind, @QueryParam("ids") String ids) {
    return service.list(kind, ids);
  }
}
