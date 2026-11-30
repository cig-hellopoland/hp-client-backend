package pl.hellopoland.service;

import org.junit.Before;
import org.junit.Test;
import pl.hellopoland.bo.*;
import pl.hellopoland.dto.*;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.exception.notfound.ResourceNotFoundException;
import pl.hellopoland.util.HelloTicket;

import java.util.Date;
import java.util.List;

import static org.junit.Assert.*;

public class TicketPoolProviderIsolationTest {
  private final Partner partner = new Partner();
  private SightEvent offer;
  private int calls;
  private TicketPoolDefinitionDTO request;
  private final TicketPoolDefinitionService service = new TicketPoolDefinitionService() {
    @Override public User getLoggedUser() { return null; }
    @Override public Portal getPortal(String name) { return new Portal(); }
    @Override HelloTicket createHelloTicket(Portal portal) {
      return new HelloTicket("unused") {
        @Override public TicketPoolDefinitionDTO addTicketPoolDefinition(TicketPoolDefinitionDTO dto, String token) {
          calls++;
          assertEquals(Long.valueOf(77), dto.sightEventId);
          var result = new TicketPoolDefinitionDTO();
          result.id = 100L;
          return result;
        }
      };
    }
  };

  @Before public void setup() {
    offer = new SightEvent();
    offer.setId(12L);
    offer.setHptId(77L);
    service.sightEventService = new SightEventService() {
      @Override public SightEvent getForPartner(Long id, Partner owner) {
        assertSame(partner, owner);
        return offer;
      }
    };
    request = new TicketPoolDefinitionDTO();
    request.sightEventId = 12L;
    request.startDate = new Date(1800000000000L);
    request.endDate = new Date(1800003600000L);
    var ticket = new TicketDefinitionDTO();
    ticket.ticketType = new TicketTypeDTO();
    ticket.ticketType.code = "NORMALNY";
    request.ticketDefinitions = List.of(ticket);
  }

  @Test public void externalProvidersNeverCreateHtPoolsEvenWithALegacyHtId() {
    for (String code : List.of("BILEDO", "NEXT_PROVIDER")) {
      offer.setTicketProviderCode(code);
      var error = fails(ConflictingException.class, () -> service.add(request, partner));
      assertTrue(error.getMessage().contains("dostawcy zewnętrznego"));
      assertEquals(Long.valueOf(12), request.sightEventId);
      assertEquals(0, calls);
    }
  }

  @Test public void htAndLegacyOffersKeepTheExistingHtPurchasePoolPath() {
    for (String code : new String[]{TicketProvider.HELLOTICKET, null}) {
      offer.setTicketProviderCode(code);
      request.sightEventId = 12L;
      var result = service.add(request, partner);
      assertEquals(Long.valueOf(100), result.id);
      assertEquals(Long.valueOf(12), result.sightEventId);
    }
    assertEquals(2, calls);
  }

  @Test public void missingHtMappingFailsLocally() {
    offer.setTicketProviderCode(TicketProvider.HELLOTICKET);
    for (Long id : new Long[]{null, 0L}) {
      offer.setHptId(id);
      fails(ConflictingException.class, () -> service.add(request, partner));
    }
    assertEquals(0, calls);
  }

  @Test public void missingOrInaccessibleOfferDoesNotReachHt() {
    offer = null;
    fails(ResourceNotFoundException.class, () -> service.add(request, partner));
    assertEquals(0, calls);
  }

  private static <T extends RuntimeException> T fails(Class<T> expected, Runnable action) {
    try {
      action.run();
      fail("Expected " + expected.getSimpleName());
    } catch (RuntimeException error) {
      if (!expected.isInstance(error)) throw error;
      return expected.cast(error);
    }
    throw new AssertionError();
  }
}
