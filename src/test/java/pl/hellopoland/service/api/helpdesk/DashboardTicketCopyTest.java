package pl.hellopoland.service.api.helpdesk;

import jakarta.annotation.security.RolesAllowed;
import org.junit.Test;
import pl.hellopoland.dto.EmailSendingReportDTO;
import pl.hellopoland.externaltickets.ExternalTicketMailer;
import pl.hellopoland.service.OrderService;
import pl.hellopoland.service.AnalyticsService;
import pl.hellopoland.service.TicketCopyLookup;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

public class DashboardTicketCopyTest {
  private final List<String> calls = new ArrayList<>();
  private final ServiceHelpdeskAPI dashboard = new ServiceHelpdeskAPI();

  public DashboardTicketCopyTest() {
    dashboard.orderService = new OrderService() {
      @Override public boolean isExternalTicketOrder(String hash) { return hash.equals("child-biledo"); }
      @Override public EmailSendingReportDTO sendTicketCopy(String hash) {
        calls.add("HT " + hash); return new EmailSendingReportDTO();
      }
      @Override public EmailSendingReportDTO sendTicketCopyToEmail(String hash, String email) {
        calls.add("HT " + hash + " " + email); return new EmailSendingReportDTO();
      }
    };
    dashboard.externalTickets = new ExternalTicketMailer() {
      @Override public EmailSendingReportDTO resend(String hash) {
        calls.add("external " + hash); return new EmailSendingReportDTO();
      }
      @Override public EmailSendingReportDTO resendToEmail(String hash, String email) {
        calls.add("external " + hash + " " + email); return new EmailSendingReportDTO();
      }
    };
  }

  @Test public void previewNeverSendsAndSelectionUsesExistingDispatch() throws Exception {
    dashboard.analyticsService = new AnalyticsService() {
      @Override public List<TicketCopyLookup.Result> previewTickets(TicketCopyLookup.Request r) {
        return List.of();
      }
      @Override public String selectedTicketOrder(TicketCopyLookup.Request r) {
        return "3220".equals(r.orderId) ? "child-biledo" : "child-ht";
      }
    };
    for (String method : List.of("previewTickets", "sendSelectedTickets")) {
      assertEquals(Set.of("root", "admin", "helpdesk_support"), Set.of(ServiceHelpdeskAPI.class
          .getMethod(method, TicketCopyLookup.Request.class).getAnnotation(RolesAllowed.class).value()));
    }
    var request = new TicketCopyLookup.Request();
    request.reference = "TR-MIX";
    dashboard.previewTickets(request);
    assertTrue(calls.isEmpty());
    request.orderId = "3220"; dashboard.sendSelectedTickets(request);
    assertEquals(List.of("external child-biledo"), calls);
    request.orderId = "3221"; dashboard.sendSelectedTickets(request);
    assertEquals(List.of("external child-biledo", "HT child-ht"), calls);
  }

  @Test public void bothButtonsUseSelectedExternalOrderOnly() {
    dashboard.sendTicketCopy("child-biledo");
    dashboard.sendTicketCopyToEmail("child-biledo", "copy@example.test");
    assertEquals(List.of("external child-biledo", "external child-biledo copy@example.test"), calls);
  }

  @Test public void helloTicketKeepsExistingHandlers() {
    dashboard.sendTicketCopy("child-ht");
    dashboard.sendTicketCopyToEmail("child-ht", "copy@example.test");
    assertEquals(List.of("HT child-ht", "HT child-ht copy@example.test"), calls);
  }

  @Test public void bothExternalActionsRetainIntegrationRoles() throws Exception {
    var roles = Set.of("root", "admin", "helpdesk_support");
    for (var method : List.of(ExternalTicketMailer.class.getMethod("resend", String.class),
        ExternalTicketMailer.class.getMethod("resendToEmail", String.class, String.class))) {
      assertEquals(roles, Set.of(method.getAnnotation(RolesAllowed.class).value()));
    }
  }
}
