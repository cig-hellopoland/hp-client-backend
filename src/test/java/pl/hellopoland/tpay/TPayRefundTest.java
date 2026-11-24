package pl.hellopoland.tpay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.Assert.*;

public class TPayRefundTest {
  @Test
  public void readsFinalCardRefundStatusFromTheSpecificRefundEndpoint() throws Exception {
    var client = new Client();
    client.responses.add(json("{\"transactionId\":\"payment\",\"total\":1,\"refundsCardsList\":[{\"refundId\":\"rf_card\"}]}"));
    client.responses.add(json("{\"refundId\":\"rf_card\",\"status\":\"authorized\",\"currency\":\"PLN\",\"amount\":12.30}"));
    var refund = client.sandboxRefunds("payment").getFirst();
    assertEquals("authorized", refund.status());
    assertEquals(0, new BigDecimal("12.30").compareTo(refund.amount()));
    assertEquals(List.of("GET /transactions/payment/refunds?limit=100&page=1", "GET /refunds/rf_card"), client.paths);
  }

  @Test
  public void partialRefundRequiresOneNewMatchingPaymentReference() throws Exception {
    var client = new Client();
    client.responses.add(json("{}"));
    client.responses.add(json("{\"transactionId\":\"payment\",\"total\":2,\"refundsList\":["
        + "{\"refundId\":\"rf_old\",\"status\":\"done\",\"currency\":\"PLN\",\"amount\":12.30},"
        + "{\"refundId\":\"rf_new\",\"status\":\"pending\",\"currency\":\"PLN\",\"amount\":12.30}]}"));
    assertEquals("rf_new", client.sandboxRefund("payment", new BigDecimal("12.30"), Set.of("rf_old")).reference());
    assertEquals(0, new BigDecimal("12.30").compareTo(client.payloads.getFirst().path("amount").decimalValue()));
    assertEquals(1, client.paths.stream().filter(path -> path.startsWith("POST")).count());
  }

  @Test(expected = IllegalStateException.class)
  public void anotherTransactionCannotBeUsedToReconcileCustomerFunds() throws Exception {
    var client = new Client();
    client.responses.add(json("{\"transactionId\":\"other\",\"total\":0}"));
    client.sandboxRefunds("payment");
  }

  private static JsonNode json(String input) throws Exception { return new ObjectMapper().readTree(input); }
  private static class Client extends TPayClient {
    final Deque<JsonNode> responses = new ArrayDeque<>();
    final List<String> paths = new ArrayList<>();
    final List<JsonNode> payloads = new ArrayList<>();
    @Override JsonNode sandboxRefundRequest(String method, String path, JsonNode payload) {
      paths.add(method + " " + path);
      if (payload != null) payloads.add(payload);
      return responses.removeFirst();
    }
  }
}
