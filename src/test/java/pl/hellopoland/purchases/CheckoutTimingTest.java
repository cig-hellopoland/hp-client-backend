package pl.hellopoland.purchases;

import com.sun.net.httpserver.HttpServer;
import jakarta.ejb.Schedule;
import org.junit.Test;
import pl.hellopoland.bo.OrderDetails;
import pl.hellopoland.externaltickets.ExternalCheckoutTransactions;
import pl.hellopoland.externaltickets.ExternalCheckoutWorker;
import pl.hellopoland.tpay.TPayClient;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class CheckoutTimingTest {
  @Test public void bothQueuesCheckNewWorkEveryTwoSeconds() throws Exception {
    for (Class<?> worker : List.of(ExternalCheckoutWorker.class, PurchaseWorker.class)) {
      assertEquals("*/2",worker.getMethod("run").getAnnotation(Schedule.class).second());
    }
  }

  @Test public void oauthDenialIsSeparateFromUncertainTransactionAndLegacyOrderStillGets403() throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    var auth = new AtomicInteger(403);
    var sent = new AtomicInteger();
    server.createContext("/oauth/auth", exchange -> {
      try (exchange) {
        byte[] bytes = "{\"access_token\":\"local-test\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(auth.get(),bytes.length);
        exchange.getResponseBody().write(bytes);
      }
    });
    server.createContext("/transactions", exchange -> {
      try (exchange) { sent.incrementAndGet(); exchange.sendResponseHeaders(503,-1); }
    });
    server.start();
    try {
      var worker = new PurchaseWorker();
      var client = new TPayClient() { @Override public boolean usesSandbox() { return true; } };
      for (var entry : Map.of("apiUrl","http://127.0.0.1:"+server.getAddress().getPort(),
          "clientId","local", "clientSecret","fixture", "notificationEmail","test@example.invalid",
          "redirectUrl","https://test.invalid").entrySet()) {
        var field = TPayClient.class.getDeclaredField(entry.getKey());
        field.setAccessible(true);
        field.set(client,entry.getValue());
      }
      worker.payments = client;
      var id = UUID.randomUUID();
      var details = new OrderDetails();
      details.setFirstName("Test"); details.setLastName("Local"); details.setEmail("test@example.invalid");
      var expiry = Instant.now().plusSeconds(600);
      var work = new PurchaseTransactions.Work(id,"OPEN_PAYMENT",Instant.now().plusSeconds(120),1400,details,
          List.of(new PurchaseTransactions.Part(1,"test","BILEDO","AWAITING_PAYMENT",1400,expiry,"sandbox",null)),
          expiry.minusSeconds(180));
      var reasons = new ArrayList<String>();
      worker.external = new ExternalCheckoutTransactions() {
        @Override public Instant recheckPurchaseReservation(long order) { return expiry; }
      };
      worker.transactions = new PurchaseTransactions() {
        @Override public List<UUID> due() { return List.of(id); }
        @Override public Work claim(UUID key) { return work; }
        @Override public Work beginPayment(Work current, Map<Long,Instant> checked) { return work; }
        @Override public void review(Work current, String reason) { reasons.add(reason); }
      };
      worker.run();
      assertEquals(List.of("TPAY_OAUTH_FAILED"),reasons);
      assertEquals(0,sent.get());
      try {
        client.createTransaction("test","ref","https://test.invalid",java.math.BigDecimal.ONE,
            "test@example.invalid","Test",false);
        fail("Authorization must fail");
      } catch (RuntimeException expected) {
        assertTrue(expected.getCause() instanceof java.io.IOException);
        assertEquals("TPAY oauth failed; status=403",expected.getCause().getMessage());
      }
      assertEquals(0,sent.get());
      auth.set(200);
      worker.run();
      assertEquals(List.of("TPAY_OAUTH_FAILED","FAILED_OPEN_PAYMENT"),reasons);
      assertEquals(1,sent.get());
    } finally { server.stop(0); }
  }
}
