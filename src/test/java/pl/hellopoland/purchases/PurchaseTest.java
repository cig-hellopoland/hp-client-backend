package pl.hellopoland.purchases;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.Test;
import pl.hellopoland.bo.*;
import pl.hellopoland.exception.conflict.ConflictingException;
import pl.hellopoland.externaltickets.ExternalCheckoutTransactions;
import pl.hellopoland.rest.JsonbConfig;
import pl.hellopoland.rest.dto.OrderIRO;
import pl.hellopoland.security.JwtVerificator;
import pl.hellopoland.service.OrderService;
import pl.hellopoland.tpay.TPayClient;
import pl.hellopoland.tpay.dto.TransactionCreated;

import java.lang.reflect.Proxy;
import java.time.*;
import java.util.*;
import static org.junit.Assert.*;

/** Fake supplier/payment ports: no real order, hold, settlement or payment is requested. */
public class PurchaseTest {
  @Test public void paymentWindowRequiresEveryHoldAndAnExtraMargin() {
    var now = Instant.parse("2026-12-08T10:00:00Z");
    var window = Duration.ofMinutes(20); var margin = Duration.ofMinutes(10);
    assertEquals(now.plus(window), PurchasePolicy.deadline(now,
        List.of(now.plusSeconds(2400), now.plusSeconds(1800)), window, margin));
    assertNull(PurchasePolicy.deadline(now, List.of(now.plusSeconds(1799)), window, margin));
    assertNull(PurchasePolicy.deadline(now, Arrays.asList(now.plusSeconds(2400), null), window, margin));
    assertNull(PurchasePolicy.deadline(now, List.of(), window, margin));
    assertFalse(PurchasePolicy.accepted(3100, 3100, 3000, now.plusSeconds(1), now));
    assertFalse(PurchasePolicy.accepted(3100, 3100, 3100, now, now));
  }

  @Test public void oneVerifiedPaymentAllocatesExactlyOnceToHtBiledoAndFutureProvider() {
    var db = new Fixture();
    assertTrue(db.tx.notification(db.root.id.toString(), true, db.callback("31.00", "31.00")));
    assertTrue(db.root.paymentAccepted); assertEquals("FULFILLING", db.root.state);
    assertEquals("HT_PAID", db.parts.getFirst().state);
    assertEquals(Map.of(2L, "11.00", 3L, "5.00"), db.allocations);
    assertEquals(2, db.notifications);
    assertTrue(db.tx.notification(db.root.id.toString(), true, db.callback("31.00", "31.00")));
    assertEquals(2, db.notifications);
    assertEquals(3100, db.parts.stream().mapToInt(p -> p.totalMinor).sum());
  }

  @Test public void wrongAmountLatePaymentAndForgedReferencesNeverFulfil() {
    for (String paid : List.of("30.00", "32.00")) {
      var db = new Fixture();
      assertTrue(db.tx.notification(db.root.id.toString(), true, db.callback("31.00", paid)));
      assertEquals("REVIEW", db.root.state); assertFalse(db.root.paymentAccepted); assertEquals(0, db.notifications);
    }
    var db = new Fixture(); db.root.paymentDeadline = Instant.now().minusSeconds(1);
    assertTrue(db.tx.notification(db.root.id.toString(), true, db.callback("31", "31")));
    assertEquals("REVIEW", db.root.state); assertEquals(0, db.notifications);
    db = new Fixture(); var values = db.callback("31", "31"); values.put("tr_id", "wrong");
    assertFalse(db.tx.notification(db.root.id.toString(), true, values));
    assertNull(db.root.paidAt); assertEquals(0, db.notifications);
    values = db.callback("31", "31"); values.put("tr_currency", "EUR");
    assertFalse(db.tx.notification(db.root.id.toString(), true, values));
    assertNull(db.root.paidAt);
  }

  @Test public void chargebackStopsChildrenAndCannotBeOverriddenByAnOlderSuccess() {
    var db = new Fixture();
    assertTrue(db.tx.notification(db.root.id.toString(), false, db.callback("31", "31")));
    assertFalse(db.root.paymentAccepted); assertEquals("REVIEW", db.root.state);
    assertEquals(Order.Status.PROBLEM, db.orders.get(1L).getStatus());
    assertEquals(2, db.notifications);
    assertTrue(db.tx.notification(db.root.id.toString(), true, db.callback("31", "31")));
    assertFalse(db.root.paymentAccepted); assertEquals("REVIEW", db.root.state);
    assertEquals(2, db.notifications);
  }

  @Test public void invalidJwsAndCommitFailureCannotAcknowledgePayment() {
    var service = new PurchaseService();
    service.signatures = new JwtVerificator() { @Override public boolean verify(String jws, String body) { return false; } };
    service.transactions = new PurchaseTransactions() {
      @Override public boolean notification(String hash, boolean success, Map<String,String> values) { throw new AssertionError("Must not dispatch"); }
    };
    assertFalse(service.ack("hash", "tr_status=true", "invalid"));
    service.signatures = new JwtVerificator() { @Override public boolean verify(String jws, String body) { return true; } };
    service.transactions = new PurchaseTransactions() {
      @Override public boolean notification(String hash, boolean success, Map<String,String> values) { throw new IllegalStateException("commit failed"); }
    };
    assertFalse(service.ack("hash", "tr_status=true", "valid"));
    assertFalse(service.ack("hash", "tr_status=unknown", "valid"));
  }

  @Test public void openingOutcomeIsNeverAutomaticallyRepeatedAndOldLeasesCannotComplete() {
    var db = new Fixture(); db.root.state = "OPEN_PAYMENT";
    db.root.nextCheckAt = Instant.now().minusSeconds(1);
    var work = db.tx.claim(db.root.id);
    assertEquals(0, work.lease().getNano() % 1000);
    var expiry = Instant.now().plusSeconds(2400);
    var opening = db.tx.beginPayment(work, Map.of(2L,expiry,3L,expiry)); assertEquals("OPENING_PAYMENT", db.root.state);
    var response = new TransactionCreated(); response.transactionId = "one";
    response.title = "statement"; response.transactionPaymentUrl = "https://payment.example.test/one";
    db.tx.paymentOpened(opening, response);
    assertEquals("WAITING_PAYMENT", db.root.state);
    assertEquals("one", db.orders.get(2L).getTPayPaymentId());
    assertNull(db.orders.get(2L).getTPayPaymentUrl());
    db.tx.paymentOpened(opening, response); // completed lease is stale
    assertEquals("WAITING_PAYMENT", db.root.state);
    db.root.state = "OPENING_PAYMENT"; db.root.processing = true;
    db.root.nextCheckAt = Instant.now().minusSeconds(1);
    assertNull(db.tx.claim(db.root.id));
    assertEquals("REVIEW", db.root.state); assertEquals("WORK_INTERRUPTED", db.root.reviewReason);
  }

  @Test public void partialFulfilmentIsVisibleAndDoesNotConfirmTheParent() {
    var db = new Fixture(); db.root.state = "FULFILLING";
    db.orders.get(1L).setStatus(Order.Status.CONFIRMED);
    db.externalState = "REVIEW";
    db.root.nextCheckAt = Instant.now().minusSeconds(1);
    var work = db.tx.claim(db.root.id); db.tx.advance(work);
    assertEquals("REVIEW", db.root.state);
    var view = db.tx.status(db.root.id.toString());
    assertEquals("ISSUED", view.parts().getFirst().state());
    assertEquals("REVIEW", view.parts().get(1).state());
    String json = JsonbConfig.getInstance().toJson(view);
    assertFalse(json.contains("fixture@example.test"));
    assertTrue(json.contains(db.root.id.toString())); assertTrue(json.contains("BILEDO"));
  }

  @Test public void parentRefreshRequiresAcceptedPaymentAndAllSupplierPartsToBeResolved() {
    var db = new Fixture(); db.root.state = "REVIEW"; db.root.paymentAccepted = true;
    db.orders.get(1L).setStatus(Order.Status.CONFIRMED);
    assertEquals("REVIEW", db.tx.refreshFulfilment(db.root.id.toString()).checkoutStatus());
    db.externalState = "ISSUED";
    assertEquals("ISSUED", db.tx.refreshFulfilment(db.root.id.toString()).checkoutStatus());
    db.root.state = "REVIEW"; db.root.paymentAccepted = false;
    assertEquals("REVIEW", db.tx.refreshFulfilment(db.root.id.toString()).checkoutStatus());
  }

  @Test public void requestKeyBindsToPayloadAndOwnerAndInvalidSelectionsFailEarly() {
    var request = new PurchaseRequest(); request.requestKey = UUID.randomUUID(); request.acceptsTerms = true;
    request.details = details();
    var line = new OrderIRO.OrderEntryIRO(); line.ticketRef = UUID.randomUUID().toString(); line.price = 1100; line.quantity = 1;
    request.entries = List.of(line); PurchaseTransactions.validate(request);
    var db = new Fixture(); db.root.requestKey = request.requestKey;
    db.root.fingerprint = PurchaseTransactions.fingerprint(request);
    assertNotNull(db.tx.existing(request));
    request.details.setEmail("other@example.test");
    try { db.tx.existing(request); fail(); } catch (ConflictingException expected) { }
    request.details = details(); db.owner = new User(); db.owner.setId(42L);
    try { db.tx.existing(request); fail(); } catch (ConflictingException expected) { }
    line.id = 1L;
    try { PurchaseTransactions.validate(request); fail(); } catch (ConflictingException expected) { }
  }

  @Test public void workerConfirmsOnlyThePaidHtChildAndDoesNotSettleExternalPartsItself() {
    var worker = new PurchaseWorker(); var operations = new ArrayList<String>();
    worker.transactions = new PurchaseTransactions() {
      @Override public void partStarting(Work work,long id,String phase) { operations.add(phase + id); }
      @Override public void partFinished(Work work,long id,Instant time) { operations.add("finish" + id); }
    };
    worker.orders = new OrderService() { @Override public void fulfilPurchaseChild(long id) { operations.add("HT" + id); } };
    worker.process(new PurchaseTransactions.Work(UUID.randomUUID(), "FULFILLING", Instant.now(), 3100, details(),
        List.of(part(1,"HELLOTICKET","HT_PAID",1500),part(2,"BILEDO","PAID",1100),part(3,"NEXT","PAID",500)), Instant.now()));
    assertEquals(List.of("HT_CONFIRMING1", "HT1", "finish1"), operations);
  }

  @Test public void workerCreatesOnlyOneParentPaymentAndValidatesProviderHoldsFirst() {
    var operations = new ArrayList<String>(); var worker = new PurchaseWorker();
    var work = new PurchaseTransactions.Work(UUID.randomUUID(), "OPEN_PAYMENT", Instant.now(), 3100, details(),
        List.of(part(1,"HELLOTICKET","HT_READY",1500),part(2,"BILEDO","AWAITING_PAYMENT",1100),part(3,"NEXT","AWAITING_PAYMENT",500)), Instant.now().plusSeconds(1200));
    worker.external = new ExternalCheckoutTransactions() {
      @Override public Instant recheckPurchaseReservation(long id) { operations.add("check"+id); return Instant.now().plusSeconds(2400); }
    };
    worker.transactions = new PurchaseTransactions() {
      @Override public Work beginPayment(Work current, Map<Long,Instant> checked) {
        assertEquals(Set.of(2L,3L),checked.keySet());
        operations.add("commit-intent"); return current;
      }
      @Override public void paymentOpened(Work current,TransactionCreated response) { operations.add("record-payment"); }
    };
    worker.payments = new TPayClient() {
      @Override public boolean usesSandbox() { return true; }
      @Override public TransactionCreated createPurchaseTransaction(String description,String hash,String ack,java.math.BigDecimal amount,String email,String name,boolean widget) {
        operations.add("TPAY"); assertEquals("31.00",amount.toPlainString());
        assertTrue(ack.endsWith("/market/purchases/"+work.id()+"/ackPayment"));
        return new TransactionCreated();
      }
    };
    worker.process(work);
    assertEquals(List.of("check2","check3","commit-intent","TPAY","record-payment"), operations);
  }

  @Test public void shortBiledoReservationCanReachOnePaymentAndFulfilTheMixedCart() {
    var db = new Fixture();
    db.root.state = "PREPARING"; db.root.paymentDeadline = null;
    var expires = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).plusSeconds(600);
    db.parts.get(1).expiresAt = expires;
    db.tx.advance(db.tx.claim(db.root.id));
    assertEquals("OPEN_PAYMENT", db.root.state);
    assertTrue(db.root.nextCheckAt.isBefore(Instant.now().plusSeconds(2)));
    assertEquals(expires.minusSeconds(180), db.root.paymentDeadline);
    db.root.nextCheckAt = Instant.now().minusSeconds(1);
    var worker = new PurchaseWorker();
    worker.transactions = db.tx;
    worker.external = new ExternalCheckoutTransactions() {
      @Override public Instant recheckPurchaseReservation(long id) {
        return id == 2 ? expires.minusSeconds(45) : expires.plusSeconds(1800);
      }
    };
    var calls = new ArrayList<String>();
    worker.payments = new TPayClient() {
      @Override public boolean usesSandbox() { return true; }
      @Override public TransactionCreated createPurchaseTransaction(String description, String hash, String ack,
          java.math.BigDecimal amount, String email, String name, boolean widget) {
        assertEquals("OPENING_PAYMENT",db.root.state);
        assertEquals(expires.minusSeconds(225), db.root.paymentDeadline);
        calls.add(hash);
        var result = new TransactionCreated();
        result.transactionId = "test"; result.title = "statement";
        result.transactionPaymentUrl = "https://payment.example.test/test";
        return result;
      }
    };
    worker.process(db.tx.claim(db.root.id));
    assertEquals(List.of(db.root.id.toString()), calls);
    assertEquals("WAITING_PAYMENT", db.root.state);
    assertEquals(db.root.paymentDeadline, db.root.nextCheckAt);
    assertEquals("https://payment.example.test/test", db.tx.status(db.root.id.toString()).redirectUrl());
    assertTrue(db.tx.notification(db.root.id.toString(), true, db.callback("31.00","31.00")));
    assertEquals("FULFILLING", db.root.state);
    assertEquals(2, db.notifications);
  }

  @Test public void disappearingTimeBeforeOpeningDoesNotCallTPay() {
    var db = new Fixture(); db.root.state = "OPEN_PAYMENT";
    var worker = new PurchaseWorker();
    worker.transactions = db.tx;
    worker.external = new ExternalCheckoutTransactions() {
      @Override public Instant recheckPurchaseReservation(long id) {
        return Instant.now().plusSeconds(id == 2 ? 359 : 2400);
      }
    };
    worker.payments = new TPayClient() {
      @Override public boolean usesSandbox() { return true; }
      @Override public TransactionCreated createPurchaseTransaction(String description, String hash, String ack,
          java.math.BigDecimal amount, String email, String name, boolean widget) {
        throw new AssertionError("Tpay must not be called");
      }
    };
    worker.process(db.tx.claim(db.root.id));
    assertFalse(db.root.processing);
    assertEquals("REVIEW",db.root.state);
    assertEquals("RESERVATION_WINDOW_TOO_SHORT",db.root.reviewReason);
    assertNull(db.root.paymentDeadline);
    assertNull(db.tx.status(db.root.id.toString()).redirectUrl());
  }

  private static OrderDetails details() {
    var details = new OrderDetails(); details.setFirstName("Jan"); details.setLastName("Test"); details.setEmail("fixture@example.test"); return details;
  }
  private static PurchaseTransactions.Part part(long id,String provider,String state,int amount) {
    return new PurchaseTransactions.Part(id,"hash"+id,provider,state,amount,Instant.now().plusSeconds(2400),"sandbox",null);
  }
  private static class Fixture {
    Purchase root = new Purchase(); List<PurchasePart> parts = new ArrayList<>();
    Map<Long,Order> orders = new HashMap<>(); Map<Long,String> allocations = new HashMap<>();
    User owner; int notifications; String externalState = "AWAITING_PAYMENT";
    PurchaseTransactions tx;
    Fixture() {
      root.id = UUID.randomUUID(); root.state = "WAITING_PAYMENT"; root.paymentDeadline = Instant.now().plusSeconds(1200);
      root.totalMinor = 3100; root.paymentStatement = "statement"; root.createdAt = Instant.now(); root.nextCheckAt = Instant.now();
      root.detailsJson = JsonbConfig.getInstance().toJson(details());
      long id = 0;
      for (String provider : List.of("HELLOTICKET","BILEDO","NEXT")) {
        var part = new PurchasePart(); part.orderId = ++id; part.purchaseId = root.id; part.providerCode = provider;
        part.totalMinor = id == 1 ? 1500 : id == 2 ? 1100 : 500; part.state = id == 1 ? "HT_READY" : "EXTERNAL";
        part.expiresAt = Instant.now().plusSeconds(2400); parts.add(part);
        var order = new Order(); order.setId(id); order.setTicketProviderCode(provider); order.setPurchaseId(root.id); orders.put(id,order);
      }
      EntityManager db = (EntityManager)Proxy.newProxyInstance(EntityManager.class.getClassLoader(),new Class[]{EntityManager.class},(p,m,a) -> {
        if (m.getName().equals("find")) {
          if (a[0] == Purchase.class) return root;
          if (a[0] == PurchasePart.class) return parts.stream().filter(part -> part.orderId.equals(a[1])).findFirst().orElse(null);
          if (a[0] == Order.class) return orders.get(a[1]);
        }
        if (m.getName().equals("createQuery")) return Proxy.newProxyInstance(TypedQuery.class.getClassLoader(),new Class[]{TypedQuery.class},(q,op,args) -> {
          if (op.getName().equals("getResultList")) return parts;
          if (op.getName().equals("getResultStream")) return java.util.stream.Stream.of(root);
          return q;
        });
        throw new AssertionError(m);
      });
      tx = new PurchaseTransactions() {{ em = db; } @Override public User getLoggedUser() { return owner; }};
      tx.external = new ExternalCheckoutTransactions() {
        @Override public boolean paymentNotification(Order order,boolean success,Map<String,String> values) {
          notifications++; if (success) allocations.put(order.getId(),values.get("tr_paid")); return true;
        }
        @Override public PurchasePartView purchasePart(long id) {
          return new PurchasePartView(orders.get(id).getTicketProviderCode(),"sandbox",externalState,
              parts.get((int)id-1).totalMinor,parts.get((int)id-1).expiresAt,null);
        }
      };
    }
    Map<String,String> callback(String target,String paid) {
      return new HashMap<>(Map.of("tr_crc",root.id.toString(),"tr_id","statement","tr_amount",target,"tr_paid",paid,"tr_currency","PLN"));
    }
  }
}
