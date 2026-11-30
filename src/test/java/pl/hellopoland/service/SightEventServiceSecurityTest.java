package pl.hellopoland.service;

import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import org.junit.Test;
import pl.hellopoland.bo.Sight;
import pl.hellopoland.config.SightEventPagedCollectionConfig;
import pl.hellopoland.enums.LanguageVersion;
import pl.hellopoland.service.api.helpdesk.SightEventServiceHelpdeskAPI;
import pl.hellopoland.service.api.market.SightEventServiceMarketAPI;
import pl.hellopoland.service.api.partner.SightEventServicePartnerAPI;

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;
import static org.junit.Assert.*;

/** Deployment permission contract; ordinary Java unit calls do not execute EJB interceptors. */
public class SightEventServiceSecurityTest {
  @Test
  public void listingDetailsAndInheritedServiceCallsRemainAvailableBehindTheirApiGuards() throws Exception {
    for (Method method : new Method[]{
        SightEventService.class.getMethod("getList", SightEventPagedCollectionConfig.class),
        SightEventService.class.getMethod("get", Long.class),
        SightEventService.class.getMethod("getPortal", String.class),
        SightEventService.class.getMethod("getLoggedUser"),
        SightEventService.class.getMethod("getLoggedPartner"),
        SightEventService.class.getMethod("getHelpdeskHptToken"),
        SightEventService.class.getMethod("getHelpdeskHptSubject"),
        SightEventService.class.getMethod("getAvailableHelloTicketCandidateIds")}) {
      for (String role : new String[]{"admin", "root", "salesman", "helpdesk_support", "partner", "user", ""}) {
        assertTrue(method.getName() + " must not acquire an implicit DenyAll for " + role,
            permits(SightEventService.class, method, role));
      }
    }
  }

  @Test
  public void inheritedEntryPointsHaveExplicitPermissionsOnTheBeanItself() throws Exception {
    for (Method method : new Method[]{
        SightEventService.class.getDeclaredMethod("getPortal", String.class),
        SightEventService.class.getDeclaredMethod("getLoggedUser"),
        SightEventService.class.getDeclaredMethod("getLoggedPartner"),
        SightEventService.class.getDeclaredMethod("getHelpdeskHptToken"),
        SightEventService.class.getDeclaredMethod("getHelpdeskHptSubject")}) {
      assertTrue(method.getName(), method.isAnnotationPresent(PermitAll.class));
    }
    Method inherited = ClassPermissionOnly.class.getMethod("getPortal", String.class);
    assertFalse("Subclass PermitAll does not cover a method declared by an unannotated superclass",
        permits(ClassPermissionOnly.class, inherited, ""));
  }

  @PermitAll
  private static class ClassPermissionOnly extends ServiceSuperclass {}

  @Test
  public void externalDraftCreationKeepsItsMethodOverrideForAdministratorsOnly() throws Exception {
    for (Method method : new Method[]{
        SightEventService.class.getMethod("createExternalDraft", Sight.class, String.class, String.class),
        SightEventService.class.getMethod("createExternalDraft", Sight.class, String.class, String.class, String.class)}) {
      assertTrue(permits(SightEventService.class, method, "admin"));
      assertTrue(permits(SightEventService.class, method, "root"));
      for (String role : new String[]{"salesman", "helpdesk_partner_manager", "helpdesk_content_manager", "helpdesk_support", "partner", "user", ""}) {
        assertFalse(role + " must not inherit PermitAll for imports", permits(SightEventService.class, method, role));
      }
    }
  }

  @Test
  public void helpdeskListKeepsItsRoleBoundaryAndAnonymousMarketReadingStillWorks() throws Exception {
    Method helpdesk = SightEventServiceHelpdeskAPI.class.getMethod("list", SightEventPagedCollectionConfig.class, LanguageVersion.class);
    for (String role : new String[]{"admin", "root", "salesman", "helpdesk_partner_manager", "helpdesk_content_manager", "helpdesk_support"}) {
      assertTrue(permits(SightEventServiceHelpdeskAPI.class, helpdesk, role));
    }
    for (String role : new String[]{"partner", "user", "usher", "helpdesk_technical", ""}) {
      assertFalse(permits(SightEventServiceHelpdeskAPI.class, helpdesk, role));
    }
    Method market = SightEventServiceMarketAPI.class.getMethod("getList", SightEventPagedCollectionConfig.class);
    assertTrue(permits(SightEventServiceMarketAPI.class, market, ""));
    Method partner = SightEventServicePartnerAPI.class.getMethod("getList", SightEventPagedCollectionConfig.class, String.class);
    assertTrue(permits(SightEventServicePartnerAPI.class, partner, "partner"));
    assertFalse(permits(SightEventServicePartnerAPI.class, partner, ""));
  }

  private static boolean permits(Class<?> bean, Method method, String role) {
    AnnotatedElement metadata = method.isAnnotationPresent(PermitAll.class)
        || method.isAnnotationPresent(DenyAll.class) || method.isAnnotationPresent(RolesAllowed.class)
        ? method : method.getDeclaringClass();
    if (metadata.isAnnotationPresent(DenyAll.class)) return false;
    if (metadata.isAnnotationPresent(PermitAll.class)) return true;
    var roles = metadata.getAnnotation(RolesAllowed.class);
    if (roles != null) return Set.of(roles.value()).contains(role);
    // WildFly 34 denies unannotated methods once any security annotation secures the bean.
    return !bean.isAnnotationPresent(PermitAll.class) && !bean.isAnnotationPresent(RolesAllowed.class)
        && !bean.isAnnotationPresent(DenyAll.class) && Arrays.stream(bean.getMethods()).noneMatch(candidate ->
            candidate.isAnnotationPresent(PermitAll.class) || candidate.isAnnotationPresent(RolesAllowed.class)
                || candidate.isAnnotationPresent(DenyAll.class));
  }
}
