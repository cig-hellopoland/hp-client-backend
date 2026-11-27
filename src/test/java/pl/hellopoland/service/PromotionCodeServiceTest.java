package pl.hellopoland.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;
import org.junit.Test;
import pl.hellopoland.bo.PromotionCampaign;
import pl.hellopoland.enums.PromotionStatus;
import pl.hellopoland.rest.dto.PromotionCodeValidationORO.Status;

public class PromotionCodeServiceTest {

  private final PromotionCodeService service = new PromotionCodeService();
  private final ZoneId zone = ZoneId.systemDefault();

  @Test
  public void checksCodeValidityByInstantAcrossTheStartOfSummerTime() {
    PromotionCampaign campaign = new PromotionCampaign();
    campaign.setStatus(PromotionStatus.ACTIVE);
    campaign.setValidFrom(instant("2026-03-29T00:30:00Z"));
    campaign.setValidTo(instant("2026-03-29T01:30:00Z"));

    var early = service.validateCampaign(campaign, instant("2026-03-29T00:29:59Z"));
    assertEquals("PROMOTION_NOT_STARTED", early.errorCode);
    assertTrue(early.message.contains("29.03.2026 o 01:30"));
    assertEquals(Status.VALID,
        service.validateCampaign(campaign, campaign.getValidFrom()).status);
    assertEquals(Status.VALID,
        service.validateCampaign(campaign, campaign.getValidTo()).status);
    var late = service.validateCampaign(campaign, instant("2026-03-29T01:30:01Z"));
    assertEquals("PROMOTION_EXPIRED", late.errorCode);
    assertTrue(late.message.contains("29.03.2026 o 03:30"));
  }

  @Test
  public void acceptsVisitOnLastConfiguredTicketValidityDay() {
    PromotionCampaign campaign = campaignValidTo(2026, 12, 31, 23, 59);

    assertTrue(service.isVisitDateWithinTicketValidity(
        campaign, date(2026, 12, 31, 0, 0)));
  }

  @Test
  public void rejectsVisitAfterConfiguredTicketValidityDay() {
    PromotionCampaign campaign = campaignValidTo(2026, 12, 31, 23, 59);

    assertFalse(service.isVisitDateWithinTicketValidity(
        campaign, date(2027, 1, 1, 0, 0)));
  }

  @Test
  public void rejectsVisitWhenTicketValidityIsNotConfigured() {
    assertFalse(service.isVisitDateWithinTicketValidity(
        new PromotionCampaign(), date(2026, 12, 31, 0, 0)));
  }

  private PromotionCampaign campaignValidTo(int year, int month, int day, int hour, int minute) {
    PromotionCampaign campaign = new PromotionCampaign();
    campaign.setTicketValidTo(date(year, month, day, hour, minute));
    return campaign;
  }

  private Date date(int year, int month, int day, int hour, int minute) {
    return Date.from(LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant());
  }

  private Date instant(String value) {
    return Date.from(Instant.parse(value));
  }
}
