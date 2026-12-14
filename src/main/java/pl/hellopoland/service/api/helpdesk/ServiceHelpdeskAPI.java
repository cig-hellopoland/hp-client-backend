package pl.hellopoland.service.api.helpdesk;

import pl.hellopoland.dto.EmailSendingReportDTO;
import pl.hellopoland.externaltickets.ExternalTicketMailer;
import pl.hellopoland.service.*;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import java.io.File;
import java.util.Date;

@Stateless
public class ServiceHelpdeskAPI {
  @Inject
  AnalyticsService analyticsService;
  @Inject
  OrderService orderService;
  @Inject
  ExternalTicketMailer externalTickets;
  @Inject
  private SightService sightService;
  @Inject
  private SightEventService sightEventService;
  @Inject
  private UserService userService;

  @RolesAllowed({"root", "admin", "salesman", "helpdesk_partner_manager",
      "helpdesk_content_manager", "helpdesk_support"})
  public File getOrdersCsvFile(Date fromDate, Date toDate) {
    return analyticsService.getOrdersCsvFile(fromDate, toDate);
  }

  @RolesAllowed({"root", "admin", "salesman", "helpdesk_partner_manager",
      "helpdesk_content_manager", "helpdesk_support"})
  public EmailSendingReportDTO sendTicketCopy(String hash) {
    if (orderService.isExternalTicketOrder(hash)) return externalTickets.resend(hash);
    return orderService.sendTicketCopy(hash);
  }

  @RolesAllowed({"root", "admin", "salesman", "helpdesk_partner_manager",
      "helpdesk_content_manager", "helpdesk_support"})
  public EmailSendingReportDTO sendTicketCopyToEmail(String hash, String email) {
    if (orderService.isExternalTicketOrder(hash)) return externalTickets.resendToEmail(hash, email);
    return orderService.sendTicketCopyToEmail(hash, email);
  }

  @RolesAllowed({"root", "admin", "helpdesk_support"})
  public java.util.List<TicketCopyLookup.Result> previewTickets(TicketCopyLookup.Request request) {
    return analyticsService.previewTickets(request);
  }

  @RolesAllowed({"root", "admin", "helpdesk_support"})
  public void sendSelectedTickets(TicketCopyLookup.Request request) {
    String hash = analyticsService.selectedTicketOrder(request);
    var report = sendTicketCopy(hash);
    if (report == null || report.validUnsentAddresses != null && report.validUnsentAddresses.length > 0
        || report.invalidAddresses != null && report.invalidAddresses.length > 0) {
      throw new pl.hellopoland.exception.conflict.ConflictingException(
          "Nie udało się potwierdzić wysyłki. Sprawdź skrzynkę przed ponowieniem.");
    }
  }

  @RolesAllowed({"root", "admin"})
  public void rebuildSearchIndices() {
    sightService.rebuildSearchIndices();
    sightEventService.rebuildSearchIndices();
  }

  @RolesAllowed({"root", "admin"})
  public void sudoAckOrder(String hash) {
    orderService.sudoAck(hash);
  }

  // TODO delete this
  @RolesAllowed({"root", "admin"})
  public void globalRework() {
    userService.globalRework();
  }
}
