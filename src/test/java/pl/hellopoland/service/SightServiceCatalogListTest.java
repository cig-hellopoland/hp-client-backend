package pl.hellopoland.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.lang.reflect.Proxy;
import java.util.List;
import org.junit.Test;
import pl.hellopoland.bo.Sight;
import pl.hellopoland.bo.User;
import pl.hellopoland.config.SightPagedCollectionConfig;
import static org.junit.Assert.*;

public class SightServiceCatalogListTest {
  @Test public void sortsPublicSightsAfterTheAccessServiceReturnsAnImmutableSnapshot() throws Exception {
    var zebra = sight(2L, "Zebra"); var alfa = sight(1L, "Alfa");
    var original = List.of(zebra, alfa);
    var result = service(original).getList(new SightPagedCollectionConfig(), null);
    assertEquals(List.of(alfa, zebra), List.copyOf(result.items));
    assertEquals(List.of(zebra, alfa), original);
  }

  @Test public void returnsAnEmptyCatalogWhenNoSightMatchesTheFilter() throws Exception {
    assertTrue(service(List.of()).getList(new SightPagedCollectionConfig(), null).items.isEmpty());
  }

  @Test public void alsoSupportsTheTranslatedPublicPath() throws Exception {
    var zebra = sight(2L, "Zebra"); var alfa = sight(1L, "Alfa");
    var service = service(List.of(zebra, alfa));
    inject(service, "translationService", new TranslationService());
    assertEquals(List.of(alfa, zebra), List.copyOf(service.getList(new SightPagedCollectionConfig(),
        pl.hellopoland.enums.LanguageVersion.PL_PL).items));
  }

  private SightService service(List<Sight> result) throws Exception {
    var service = new SightService();
    service.em = (EntityManager) Proxy.newProxyInstance(getClass().getClassLoader(),
        new Class<?>[]{EntityManager.class}, (proxy, method, args) -> {
          if (!method.getName().equals("createQuery")) throw new AssertionError(method);
          return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{TypedQuery.class},
              (query, operation, values) -> {
                if (operation.getName().equals("getResultList")) return result;
                throw new AssertionError(operation);
              });
        });
    inject(service, "userService", new UserService() {
      @Override public User getLoggedUser() { return null; }
    });
    inject(service, "partnerUserAccessService", new PartnerUserAccessService() {
      @Override public User getLoggedUser() { return null; }
    });
    return service;
  }

  private void inject(SightService service, String name, Object value) throws Exception {
    var field = SightService.class.getDeclaredField(name); field.setAccessible(true); field.set(service, value);
  }

  private Sight sight(long id, String name) {
    var sight = new Sight(); sight.setId(id); sight.setName(name);
    sight.setDefaultLanguage(pl.hellopoland.enums.LanguageVersion.PL_PL); return sight;
  }
}
