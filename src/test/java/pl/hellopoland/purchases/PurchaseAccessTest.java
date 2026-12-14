package pl.hellopoland.purchases;

import jakarta.annotation.security.DeclareRoles;
import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.annotation.security.RunAs;
import jakarta.ejb.Remote;
import jakarta.ws.rs.Path;
import org.junit.Test;
import pl.hellopoland.rest.helpdesk.HelpdeskPurchaseRestService;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;

import static org.junit.Assert.*;

public class PurchaseAccessTest {
  private static Method transaction(String name) {
    return Arrays.stream(PurchaseTransactions.class.getDeclaredMethods())
        .filter(m -> m.getName().equals(name) && java.lang.reflect.Modifier.isPublic(m.getModifiers()))
        .findFirst().orElseThrow();
  }

  @Test public void guestAndVerifiedCallbackCanReachOnlyExplicitLocalOperations() {
    assertFalse(PurchaseTransactions.class.isAnnotationPresent(Path.class));
    assertFalse(PurchaseTransactions.class.isAnnotationPresent(Remote.class));
    assertFalse(PurchaseTransactions.class.isAnnotationPresent(PermitAll.class));
    assertTrue(PurchaseService.class.isAnnotationPresent(PermitAll.class));
    for (String name : Set.of("start", "existing", "status", "notification")) {
      Method method = transaction(name);
      assertTrue(name, method.isAnnotationPresent(PermitAll.class));
      assertFalse(name, method.isAnnotationPresent(DenyAll.class));
      assertFalse(name, method.isAnnotationPresent(RolesAllowed.class));
    }
  }

  @Test public void scheduledWorkHasItsOwnRole() {
    RunAs caller = PurchaseWorker.class.getAnnotation(RunAs.class);
    assertNotNull(caller);
    assertEquals("purchase_worker", caller.value());
    assertArrayEquals(new String[]{caller.value()}, PurchaseWorker.class.getAnnotation(DeclareRoles.class).value());
    for (String name : Set.of("due", "claim", "review", "partStarting", "partFinished", "advance",
        "beginPayment", "paymentOpened")) {
      Method method = transaction(name);
      assertFalse(name, method.isAnnotationPresent(PermitAll.class));
      assertArrayEquals(name, new String[]{caller.value()}, method.getAnnotation(RolesAllowed.class).value());
    }
  }

  @Test public void manualRefreshStillRequiresHelpdeskAccessAtBothLayers() {
    var roles = Set.of("root", "admin", "helpdesk_support");
    var method = transaction("refreshFulfilment");
    assertEquals(roles, Set.of(method.getAnnotation(RolesAllowed.class).value()));
    assertFalse(method.isAnnotationPresent(PermitAll.class));
    assertEquals(roles, Set.of(HelpdeskPurchaseRestService.class.getAnnotation(RolesAllowed.class).value()));
  }
}
