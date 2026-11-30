package pl.hellopoland.externaltickets;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.Test;
import pl.hellopoland.exception.conflict.ConflictingException;
import java.lang.reflect.Proxy;
import java.util.*;
import static org.junit.Assert.*;

public class ExternalCatalogConflictsTest {
  @Test
  public void normalizesPolishNamesAndIdentifiersWithoutTreatingPunctuationAsSql() {
    assertEquals("muzeumlodzi", ExternalCatalogConflicts.normalize(" Muzeum Łodzi! "));
    assertEquals("5210000000", ExternalCatalogConflicts.normalize("521-000-00-00"));
    assertEquals("muzeum100", ExternalCatalogConflicts.normalize("Muzeum %_100"));
  }

  @Test
  public void changedCandidateStateInvalidatesTheCreationAcknowledgement() {
    var db = new Database();
    db.rows = List.<Object[]>of(new Object[]{10L, "Muzeum", "hp@test.example", "123", "Łódź", "Plac 1", false});
    var first = db.service.partners("BILEDO", "sandbox", "p", "Muzeum", null, null);
    assertTrue(first.candidates().getFirst().selectable());
    db.service.requireReviewed(first, first.reviewToken());
    db.rows = List.<Object[]>of(new Object[]{10L, "Muzeum", "hp@test.example", "123", "Łódź", "Plac 1", true});
    var blocked = db.service.partners("BILEDO", "sandbox", "p", "Muzeum", null, null);
    assertFalse(blocked.candidates().getFirst().selectable());
    try {
      db.service.requireReviewed(blocked, first.reviewToken());
      fail("An old acknowledgement cannot approve a changed candidate list");
    } catch (ConflictingException expected) { assertNotEquals(first.reviewToken(), blocked.reviewToken()); }
    assertNotEquals(blocked.reviewToken(), db.service.partners("BILEDO", "production", "p", "Muzeum", null, null).reviewToken());
  }

  @Test
  public void venueSuggestionsAndManualSearchAreScopedToTheLinkedHpPartner() {
    var db = new Database();
    db.partner = 10L;
    db.rows = List.<Object[]>of(
        new Object[]{1L, "Muzeum", "Łódź", "Plac 1", 11L, "Inny partner", true, false},
        new Object[]{2L, "Muzeum", "Łódź", "Plac 1", 10L, "Właściwy partner", true, false},
        new Object[]{3L, "Muzeum", "Łódź", "Plac 1", 10L, "Właściwy partner", true, true});
    var review = db.service.venues("BILEDO", "sandbox", "p", "v", "Muzeum", "Łódź", "Plac 1", null);
    assertEquals(List.of(2L, 3L), review.candidates().stream().map(ExternalCatalogConflicts.Candidate::id).toList());
    assertTrue(review.candidates().getFirst().selectable());
    assertFalse(review.candidates().get(1).selectable());
    db.service.venues("BILEDO", "sandbox", "p", "v", "Muzeum", "Łódź", "Plac 1", "inny partner");
    assertEquals(3, db.venueParameters.size());
    assertTrue(db.venueParameters.stream().allMatch(params -> Objects.equals(params.get("owner"), 10L)));
  }

  @Test
  public void anInvalidSavedVenueLinkBlocksImportInsteadOfAllowingCreationFromAnEmptyList() {
    var db = new Database();
    db.partner = 10L;
    db.venue = 1L;
    db.rows = List.<Object[]>of(new Object[]{1L, "Muzeum", "Łódź", "Plac 1", 11L, "Inny partner", true, false});
    try {
      db.service.venues("BILEDO", "sandbox", "p", "v", "Muzeum", "Łódź", "Plac 1", null);
      fail("An existing foreign-owner link must not look like no matches");
    } catch (ConflictingException expected) { assertTrue(expected.getMessage().contains("powiązanie")); }
  }

  @Test
  public void aSavedVenueLinkOfTheCorrectPartnerIsStillReturned() {
    var db = new Database();
    db.partner = 10L;
    db.venue = 2L;
    db.rows = List.<Object[]>of(new Object[]{2L, "Muzeum", "Łódź", "Plac 1", 10L, "Właściwy partner", true, false});
    var review = db.service.venues("BILEDO", "sandbox", "p", "v", "Inna nazwa", null, null, null);
    assertEquals(Long.valueOf(2L), review.linkedId());
    assertTrue(review.candidates().getFirst().selectable());
  }

  @Test
  public void offersKeepTheSupplierAndExistingSourceBinding() {
    var db = new Database();
    db.rows = List.<Object[]>of(
        new Object[]{1L, "Wystawa", "HELLOTICKET", true, false, true, true, false},
        new Object[]{2L, "Wystawa", "BILEDO", true, false, false, false, false},
        new Object[]{3L, "Wystawa", "BILEDO", true, false, false, true, true});
    var selection = new ExternalTicketSelection("BILEDO", "sandbox", "p", "e", "v", null, null, null, null);
    var review = db.service.offers(22, "Wystawa", selection, null);
    assertFalse(review.candidates().getFirst().selectable());
    assertFalse(review.candidates().get(1).selectable());
    assertTrue(review.candidates().get(2).selectable());
    assertEquals(Long.valueOf(3), review.linkedId());
  }

  private static class Database {
    List<Object[]> rows = List.of();
    Long partner;
    Long venue;
    List<Map<String, Object>> venueParameters = new ArrayList<>();
    final ExternalCatalogConflicts service = new ExternalCatalogConflicts();
    Database() {
      service.em = (EntityManager) Proxy.newProxyInstance(EntityManager.class.getClassLoader(), new Class<?>[]{EntityManager.class},
          (proxy, method, args) -> {
            String sql = (String) args[0];
            Map<String, Object> parameters = new HashMap<>();
            return Proxy.newProxyInstance(Query.class.getClassLoader(), new Class<?>[]{Query.class}, (query, operation, values) -> {
              if (operation.getName().equals("setParameter")) parameters.put(values[0].toString(), values[1]);
              if (!operation.getName().equals("getResultList")) return query;
              if (sql.startsWith("select partner_id")) return partner == null ? List.of() : List.of(partner);
              if (sql.contains("select sight_id")) return venue == null ? List.of() : List.of(venue);
              if (sql.contains("from sight s")) {
                assertTrue("Filter ownership before pagination", sql.contains("where s.partner_id=:owner and ("));
                venueParameters.add(parameters);
                return rows.stream().filter(row -> Objects.equals(row[4], parameters.get("owner"))).toList();
              }
              return rows;
            });
          });
    }
  }
}
