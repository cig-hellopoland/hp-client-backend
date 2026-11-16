package pl.hellopoland.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.hibernate.grammars.hql.HqlLexer;
import org.hibernate.grammars.hql.HqlParser;
import org.junit.Before;
import org.junit.Test;
import pl.hellopoland.bo.Partner;
import pl.hellopoland.bo.User;
import pl.hellopoland.bo.UserRole.Role;
import pl.hellopoland.dto.PartnerDTO;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.exception.conflict.ExternalSystemException;
import pl.hellopoland.util.HelloTicket;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/** Runs the real HP synchronization with database results and the HT client replaced. */
public class PartnerEmailSynchronizationTest {
  private final Partner partner = new Partner();
  private final UserService users = new UserService();
  private User owner;
  private List<User> candidates;
  private long conflicts;
  private int htCalls;
  private int flushes;
  private boolean htFails;
  private PartnerDTO synchronizedPartner;

  private final HelloTicket ht = new HelloTicket("http://unused.invalid") {
    @Override
    public PartnerDTO updatePartner(Long id, PartnerDTO dto, String token) {
      assertTrue("HP constraints must be checked before calling HT", flushes > 0);
      assertEquals(Long.valueOf(227), id);
      assertEquals("helpdesk-token", token);
      htCalls++;
      if (htFails) throw new ExternalSystemException("HT unavailable");
      synchronizedPartner = dto;
      return dto;
    }
  };
  private final HellopolandService service = new HellopolandService() {
    @Override protected HelloTicket credentialsHelloTicket() { return ht; }
    @Override public String getHelpdeskHptToken() { return "helpdesk-token"; }
  };

  @Before
  public void setUp() throws Exception {
    partner.setId(327L);
    partner.setHptId(227L);
    partner.setName("Funzeum Spółka z o.o.");
    owner = account(350L, "funzeum@hello-poland.pl");
    candidates = List.of(owner);
    EntityManager em = (EntityManager) Proxy.newProxyInstance(
        EntityManager.class.getClassLoader(), new Class<?>[]{EntityManager.class},
        (proxy, method, args) -> {
          if (method.getName().equals("flush")) { flushes++; return null; }
          if (method.getName().equals("createQuery")) {
            return query((String) args[0], (Class<?>) args[1]);
          }
          throw new AssertionError("Unexpected EntityManager call: " + method.getName());
        });
    users.em = em;
    service.em = em;
    Field field = HellopolandService.class.getDeclaredField("userService");
    field.setAccessible(true);
    field.set(service, users);
  }

  @Test
  public void funzeumMismatchedLoginIsUpdatedTogetherWithCardAndHt() {
    partner.setEmail(" GLIWICE@FUNZEUM.PL ");
    service.synchronizePartnerWithHpt(partner, "funzeum@coigdzie.eu");
    assertSynchronized("gliwice@funzeum.pl");
    assertTrue(owner.hasRole(Role.PARTNER));
    assertTrue(owner.hasRole(Role.USHER));
    assertFalse(owner.isDeleted());
    assertFalse(owner.isBlocked());
  }

  @Test
  public void savingOtherCompanyFieldsAlsoRepairsMismatchedLogin() {
    partner.setEmail("funzeum@coigdzie.eu");
    service.synchronizePartnerWithHpt(partner, partner.getEmail());
    assertSynchronized("funzeum@coigdzie.eu");
  }

  @Test
  public void previousEmailStillSelectsCorrectAccountAmongMultiplePartnerUsers() {
    User staff = account(351L, "staff@example.com");
    candidates = List.of(staff, owner);
    partner.setEmail("gliwice@funzeum.pl");
    service.synchronizePartnerWithHpt(partner, " FUNZEUM@HELLO-POLAND.PL ");
    assertSynchronized("gliwice@funzeum.pl");
    assertEquals("staff@example.com", staff.getEmail());
  }

  @Test
  public void multipleAccountsWithoutPreviousEmailMatchAreRejected() {
    User staff = account(351L, "staff@example.com");
    candidates = List.of(staff, owner);
    assertRejected("jednoznacznie");
    assertEquals("staff@example.com", staff.getEmail());
  }

  @Test
  public void multipleCaseInsensitivePreviousEmailMatchesAreRejected() {
    candidates = List.of(owner, account(351L, "FUNZEUM@HELLO-POLAND.PL"));
    partner.setEmail("gliwice@funzeum.pl");
    try {
      service.synchronizePartnerWithHpt(partner, owner.getEmail());
      fail("Expected ambiguous account rejection");
    } catch (ConflictingException expected) {
      assertTrue(expected.getMessage().contains("jednoznacznie"));
      assertEquals(0, htCalls);
      assertEquals("funzeum@hello-poland.pl", owner.getEmail());
    }
  }

  @Test
  public void missingMainAccountIsRejected() {
    candidates = List.of();
    assertRejected("Nie znaleziono");
  }

  @Test
  public void occupiedLoginIsRejectedBeforeChangingAccountOrCallingHt() {
    conflicts = 1;
    assertRejected("już używany");
  }

  @Test
  public void unchangedLoginDoesNotConflictWithItsOwnAccount() {
    partner.setEmail(owner.getEmail());
    service.synchronizePartnerWithHpt(partner, owner.getEmail());
    assertSynchronized(owner.getEmail());
  }

  @Test
  public void partnerWithoutHtLinkStillGetsItsHpLoginRepaired() {
    partner.setHptId(null);
    partner.setEmail("gliwice@funzeum.pl");
    service.synchronizePartnerWithHpt(partner, "funzeum@coigdzie.eu");
    assertEquals(partner.getEmail(), owner.getEmail());
    assertEquals(0, htCalls);
  }

  @Test
  public void blankNewEmailIsRejectedBeforeChangingAccount() {
    partner.setEmail("  ");
    try {
      service.synchronizePartnerWithHpt(partner, "funzeum@coigdzie.eu");
      fail("Expected blank email rejection");
    } catch (ConflictingException expected) {
      assertEquals("funzeum@hello-poland.pl", owner.getEmail());
      assertEquals(0, htCalls);
    }
  }

  @Test
  public void htFailurePropagatesToTheCallingTransaction() {
    htFails = true;
    partner.setEmail("gliwice@funzeum.pl");
    try {
      service.synchronizePartnerWithHpt(partner, "funzeum@coigdzie.eu");
      fail("HT error must not be swallowed");
    } catch (ExternalSystemException expected) {
      assertEquals("HT unavailable", expected.getMessage());
      assertEquals(1, htCalls);
    }
  }

  private void assertRejected(String messagePart) {
    partner.setEmail("gliwice@funzeum.pl");
    try {
      service.synchronizePartnerWithHpt(partner, "funzeum@coigdzie.eu");
      fail("Expected synchronization rejection");
    } catch (ConflictingException expected) {
      assertTrue(expected.getMessage(), expected.getMessage().contains(messagePart));
      assertEquals("funzeum@hello-poland.pl", owner.getEmail());
      assertEquals(0, htCalls);
      assertEquals(0, flushes);
    }
  }

  private void assertSynchronized(String email) {
    assertEquals(email, partner.getEmail());
    assertEquals(email, owner.getEmail());
    assertEquals(1, htCalls);
    assertEquals(partner.getHptId(), synchronizedPartner.id);
    assertEquals(partner.getName(), synchronizedPartner.name);
    assertEquals(email, synchronizedPartner.email);
  }

  private User account(Long id, String email) {
    User user = new User(Role.PARTNER, Role.USHER);
    user.setId(id);
    user.setPartner(partner);
    user.setEmail(email);
    return user;
  }

  private Object query(String hql, Class<?> resultType) {
    HqlParser parser = new HqlParser(new CommonTokenStream(new HqlLexer(CharStreams.fromString(hql))));
    parser.statement();
    assertEquals("Synchronization HQL must parse", 0, parser.getNumberOfSyntaxErrors());
    Map<String, Object> parameters = new HashMap<>();
    return Proxy.newProxyInstance(TypedQuery.class.getClassLoader(), new Class<?>[]{TypedQuery.class},
        (proxy, method, args) -> {
          if (method.getName().equals("setParameter")) {
            parameters.put((String) args[0], args[1]);
            return proxy;
          }
          if (method.getName().equals("getResultList")) {
            assertEquals(User.class, resultType);
            assertTrue(hql.contains("roles.role = :role"));
            assertTrue(hql.contains("u.partner = :partner"));
            assertTrue(hql.contains("u.deleted = false"));
            assertEquals(Map.of("partner", partner, "role", Role.PARTNER), parameters);
            return candidates;
          }
          if (method.getName().equals("getSingleResult")) {
            assertEquals(Long.class, resultType);
            assertTrue(hql.contains("lower(trim(u.email)) = :email"));
            assertTrue(hql.contains("u <> :user"));
            assertFalse("Deleted accounts can also reserve a unique login", hql.contains("deleted"));
            assertEquals(Map.of("email", partner.getEmail().trim().toLowerCase(java.util.Locale.ROOT),
                "user", owner), parameters);
            return conflicts;
          }
          throw new AssertionError("Unexpected query call: " + method.getName());
        });
  }
}
