package pl.hellopoland.rest.helpdesk;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import pl.hellopoland.bo.TicketProvider;

import java.util.List;

@Stateless
@Path("/helpdesk/integrations/ticket-providers")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({"root", "admin"})
public class HelpdeskTicketProviderRestService {
  @PersistenceContext
  private EntityManager entityManager;

  @GET
  public List<TicketProvider> providers() {
    return entityManager.createQuery(
        "select p from TicketProvider p order by p.displayName, p.code", TicketProvider.class)
        .getResultList();
  }
}
