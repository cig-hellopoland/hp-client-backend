package pl.hellopoland.externaltickets;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.Test;
import pl.hellopoland.bo.Partner;
import pl.hellopoland.bo.Sight;
import pl.hellopoland.dto.SightDTO;
import pl.hellopoland.service.SightService;
import java.lang.reflect.Proxy;
import java.util.List;
import static org.junit.Assert.*;

public class ExternalVenueContentTest {
  @Test public void newVenuesReceiveTheAvailableAddressAndSafeSupplierDescription() {
    var fixture = new Fixture();
    fixture.service.venue("BILEDO", "sandbox", "p", "v", null, "Muzeum", "Warszawa", "Testowa 1", "Opis & plan\nZwiedzanie", "reviewed");
    assertNotNull(fixture.created);
    assertEquals("Warszawa", fixture.created.location.city);
    assertEquals("Testowa 1", fixture.created.location.street);
    assertEquals("Opis &amp; plan<br>Zwiedzanie", fixture.created.description);
    assertEquals(Boolean.FALSE, fixture.created.published);
  }

  @Test public void linkingAnExistingVenueDoesNotReplaceItsAddressDescriptionOrName() {
    var fixture = new Fixture();
    fixture.service.venue("BILEDO", "sandbox", "p", "v", 200L, "Nazwa dostawcy", "Inne miasto", "Inna 2", "Inny opis", null);
    assertNull(fixture.created);
    assertEquals("Nazwa HP", fixture.target.getName());
    assertEquals("Opis HP", fixture.target.getDescription());
    assertEquals("Adres HP", fixture.target.getLocation().getStreet());
  }

  @Test public void anAlreadyLinkedVenueAlsoKeepsItsManualContent() {
    var fixture = new Fixture(); fixture.mapped = true;
    fixture.service.venue("BILEDO", "sandbox", "p", "v", null, "Nazwa dostawcy", null, null, "Nowy opis", null);
    assertNull(fixture.created);
    assertEquals("Opis HP", fixture.target.getDescription());
  }

  private static class Fixture {
    final ExternalCatalogLinks service = new ExternalCatalogLinks();
    final Partner owner = new Partner();
    final Sight target = new Sight();
    SightDTO created;
    boolean mapped;
    Fixture() {
      owner.setId(100L); target.setId(200L); target.setPartner(owner);
      target.setName("Nazwa HP"); target.setDescription("Opis HP");
      var location = new pl.hellopoland.bo.Location(); location.setStreet("Adres HP"); target.setLocation(location);
      service.sights = new SightService() {
        @Override public Sight create(SightDTO dto, Partner partner) { created = dto; return target; }
      };
      service.conflicts = new ExternalCatalogConflicts() {
        @Override public Review venues(String provider, String env, String partner, String venue, String name, String city, String street, String search) {
          return new Review(List.of(), "reviewed", null, false);
        }
      };
      service.em = (EntityManager) Proxy.newProxyInstance(EntityManager.class.getClassLoader(), new Class<?>[]{EntityManager.class},
          (proxy, operation, arguments) -> {
            if (operation.getName().equals("find")) return arguments[0] == Partner.class ? owner : target;
            String sql = (String) arguments[0];
            return Proxy.newProxyInstance(Query.class.getClassLoader(), new Class<?>[]{Query.class},
                (query, method, args) -> switch (method.getName()) {
                  case "getSingleResult", "executeUpdate" -> 1;
                  case "getResultList" -> sql.contains("select partner_id") ? List.of(100L)
                      : sql.contains("select sight_id") && mapped ? List.of(200L) : List.of();
                  default -> query;
                });
          });
    }
  }
}
