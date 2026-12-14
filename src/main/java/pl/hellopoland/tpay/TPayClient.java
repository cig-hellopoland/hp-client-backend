package pl.hellopoland.tpay;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ejb.Stateless;
import org.bouncycastle.util.encoders.Base64;
import pl.hellopoland.tpay.dto.*;
import pl.hellopoland.service.ServiceSuperclass;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import com.fasterxml.jackson.annotation.JsonInclude;


@Stateless
public class TPayClient extends ServiceSuperclass {

  private HttpClient httpClient = HttpClient.newHttpClient();
  private final HttpClient refundClient = HttpClient.newBuilder()
      .connectTimeout(java.time.Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
  //private ObjectMapper om = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  private ObjectMapper om = new ObjectMapper()
          .setSerializationInclusion(JsonInclude.Include.NON_NULL)
          .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  private String clientId = ServiceSuperclass.properties.getProperty("tpay.clientId");
  private String clientSecret = ServiceSuperclass.properties.getProperty("tpay.clientSecret");
  private String apiUrl = ServiceSuperclass.properties.getProperty("tpay.apiUrl");
  private String notificationEmail = ServiceSuperclass.properties.getProperty("tpay.notification.email");
  private String redirectUrl = ServiceSuperclass.properties.getProperty("tpay.redirectUrl");

  public boolean usesSandbox() {
    return apiUrl != null && "https://openapi.sandbox.tpay.com".equals(apiUrl.replaceAll("/+$", ""));
  }

  public record Refund(String reference, String status, BigDecimal amount, String currency) {
    public Refund {
      if (reference == null || !reference.matches("[A-Za-z0-9_-]{1,255}") || status == null || status.isBlank()
          || amount == null || amount.signum() <= 0 || currency == null) {
        throw new IllegalArgumentException("Incomplete TPay refund response");
      }
    }
  }

  public java.util.List<Refund> sandboxRefunds(String transactionId) {
    var result = new java.util.ArrayList<Refund>();
    var references = new java.util.HashSet<String>();
    int page = 1;
    JsonNode response;
    do {
      response = sandboxRefundRequest("GET", "/transactions/" + refundIdentifier(transactionId)
          + "/refunds?limit=100&page=" + page, null);
      if (!transactionId.equals(response.path("transactionId").asText())) throw new IllegalStateException("Refund transaction mismatch");
      for (String field : java.util.List.of("refundsList", "refundsCardsList", "refundsNoAccountList")) {
        for (JsonNode item : response.path(field)) {
          String reference = refundIdentifier(item.path("refundId").asText());
          if (!references.add(reference)) throw new IllegalStateException("Repeated refund reference");
          JsonNode refund = item.hasNonNull("status") ? item
              : sandboxRefundRequest("GET", "/refunds/" + reference, null);
          if (!reference.equals(refund.path("refundId").asText())) throw new IllegalStateException("Refund reference mismatch");
          result.add(new Refund(refund.path("refundId").asText(), refund.path("status").asText(),
              refund.path("amount").decimalValue(), refund.path("currency").asText()));
        }
      }
      page++;
      if (page > 100 && (page - 1) * 100L < response.path("total").asLong()) {
        throw new IllegalStateException("Refund pagination limit exceeded");
      }
    } while ((page - 1) * 100L < response.path("total").asLong());
    return result;
  }

  public Refund sandboxRefund(String transactionId, BigDecimal amount, java.util.Set<String> existing) {
    if (amount == null || amount.signum() <= 0) throw new IllegalArgumentException("Invalid refund amount");
    sandboxRefundRequest("POST", "/transactions/" + refundIdentifier(transactionId) + "/refunds",
        om.createObjectNode().put("amount", amount));
    var fresh = sandboxRefunds(transactionId).stream().filter(refund -> !existing.contains(refund.reference())
        && "PLN".equals(refund.currency()) && amount.compareTo(refund.amount()) == 0).toList();
    if (fresh.size() != 1) throw new IllegalStateException("Refund outcome needs reconciliation");
    return fresh.getFirst();
  }

  private String refundIdentifier(String value) {
    if (value == null || !value.matches("[A-Za-z0-9_-]{1,255}")) throw new IllegalArgumentException("Invalid payment reference");
    return value;
  }

  JsonNode sandboxRefundRequest(String method, String path, JsonNode payload) {
    if (!usesSandbox()) throw new IllegalStateException("External refunds require TPay sandbox");
    try {
      var request = HttpRequest.newBuilder(URI.create(apiUrl.replaceAll("/+$", "") + path))
          .timeout(java.time.Duration.ofSeconds(15)).header("Authorization", "Bearer " + sandboxRefundToken())
          .header("Content-Type", "application/json")
          .method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
              : HttpRequest.BodyPublishers.ofString(payload.toString()));
      var response = refundClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() < 200 || response.statusCode() >= 300) throw new IllegalStateException("TPay refund HTTP " + response.statusCode());
      JsonNode data = om.readTree(response.body());
      if (!java.util.Set.of("success", "pending").contains(data.path("result").asText())) {
        throw new IllegalStateException("TPay refund rejected");
      }
      return data;
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("TPay refund interrupted", failure);
    } catch (IOException failure) { throw new IllegalStateException("TPay refund communication failed", failure); }
  }

  private String sandboxRefundToken() throws IOException, InterruptedException {
    String basic = Base64.toBase64String((clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
    var request = HttpRequest.newBuilder(URI.create(apiUrl.replaceAll("/+$", "") + "/oauth/auth"))
        .timeout(java.time.Duration.ofSeconds(15)).header("Authorization", "Basic " + basic)
        .POST(HttpRequest.BodyPublishers.noBody()).build();
    var response = refundClient.send(request, HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() != 200) throw new IllegalStateException("TPay refund authentication failed");
    String token = om.readTree(response.body()).path("access_token").asText();
    if (token.isBlank()) throw new IllegalStateException("TPay refund token missing");
    return token;
  }

  public TransactionCreated createTransaction(String description, String hash, String ackUrl, BigDecimal totalPrice,
                                              String email, String name, boolean widget) {
    // Keep the legacy /market/orders exception contract.
    try {
      return createPurchaseTransaction(description, hash, ackUrl, totalPrice, email, name, widget);
    } catch (OAuthFailure failure) {
      if (failure.getCause() instanceof RuntimeException cause) throw cause;
      throw new RuntimeException(failure.getCause());
    }
  }

  public TransactionCreated createPurchaseTransaction(String description, String hash, String ackUrl, BigDecimal totalPrice,
                                                      String email, String name, boolean widget) {
    try {
      return createTransactionInternal(description, hash, ackUrl, totalPrice, email, name, widget);
    } catch (IOException e) {
      throw new RuntimeException(e);
    } catch (InterruptedException e) {
      throw new RuntimeException(e);
    }
  }

  private TransactionCreated createTransactionInternal(String description, String hash, String ackUrl,
                                                       BigDecimal totalPrice, String email, String name,
                                                       boolean widget) throws IOException, InterruptedException {
    long started = System.nanoTime();
    String accessToken;
    try {
      accessToken = login();
    } catch (IOException | InterruptedException | RuntimeException failure) {
      if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
      // No request to /transactions was sent. Do not classify later failures as OAuth failures.
      throw new OAuthFailure(failure);
    } finally {
      logger.log(System.Logger.Level.INFO, "TPAY phase=OAUTH elapsedMs=" + (System.nanoTime()-started)/1_000_000);
    }
    String transactionUrl = apiUrl + "/transactions";
    CreateTransaction requestJson = prepareRequestJson(description, hash, ackUrl, totalPrice, email, name, widget);
    String requestJsonString = om.writeValueAsString(requestJson);

      HttpRequest request = HttpRequest.newBuilder()
        .uri(URI.create(transactionUrl))
        .timeout(java.time.Duration.ofSeconds(25))
        .POST(HttpRequest.BodyPublishers.ofString(requestJsonString))
        .header("Content-Type", "application/json")
        .header("Authorization", "Bearer " + accessToken)
        .build();
    started = System.nanoTime();
    HttpResponse<String> response;
    try {
      response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    } finally {
      logger.log(System.Logger.Level.INFO, "TPAY phase=TRANSACTION elapsedMs=" + (System.nanoTime()-started)/1_000_000);
    }
      int sc = response.statusCode();
      String body = response.body();

      logger.log(System.Logger.Level.INFO, "TPAY /transactions status=" + sc);

      if (sc < 200 || sc >= 300) {
          throw new RuntimeException("TPAY /transactions failed; status=" + sc);
      }

      return om.readValue(body, TransactionCreated.class);
  }

  private CreateTransaction prepareRequestJson(String description, String hash, String ackUrl,
                                               BigDecimal totalPrice, String email, String name,
                                               boolean widget) {
    CreateTransaction createTransaction = new CreateTransaction();
    createTransaction.description = description;
    createTransaction.hiddenDescription = hash;
    createTransaction.amount = totalPrice;
    createTransaction.payer = new Payer();
    createTransaction.payer.email = email;
    createTransaction.payer.name = name;
    createTransaction.callbacks = new Callbacks();
    createTransaction.callbacks.notification = new Notification();
    createTransaction.callbacks.notification.email = notificationEmail;
    createTransaction.callbacks.notification.url = ackUrl;
    createTransaction.callbacks.payerUrls = new PayerUrls();
    createTransaction.callbacks.payerUrls.success = buildPayerSuccessUrl(redirectUrl, hash, widget);
    createTransaction.callbacks.payerUrls.error = redirectUrl;
    return createTransaction;
  }

  static String buildPayerSuccessUrl(String redirectUrl, String hash, boolean widget) {
    String confirmationPath = widget ? "/widget/order/" : "/zamowienie";
    return redirectUrl + confirmationPath + "?id=" + hash;
  }

  /*private String login() throws IOException, InterruptedException {
    String tokenEndpoint = apiUrl + "/oauth/auth";
    HttpRequest request = HttpRequest.newBuilder()
        .uri(URI.create(tokenEndpoint))
        .POST(HttpRequest.BodyPublishers.noBody())
        .header("Authorization", "Basic " + Base64.toBase64String((clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8)))
        .build();
    HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    JsonNode responseJson = om.readTree(response.body());
    return responseJson.get("access_token").textValue();
  }*/

    @jakarta.ejb.ApplicationException(rollback = true)
    public static final class OAuthFailure extends RuntimeException {
      private static final long serialVersionUID = 1L;
      public OAuthFailure(Throwable cause) { super("TPAY OAuth unavailable", cause); }
    }

    private String login() throws IOException, InterruptedException {
        String tokenEndpoint = apiUrl + "/oauth/auth";
        String basic = Base64.toBase64String((clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(tokenEndpoint))
                .timeout(java.time.Duration.ofSeconds(20))
                .POST(HttpRequest.BodyPublishers.noBody())
                .header("Authorization", "Basic " + basic)
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        System.out.println("TPAY /oauth/auth status=" + response.statusCode());

        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("TPAY oauth failed; status=" + response.statusCode());
        }

        JsonNode responseJson = om.readTree(response.body());
        JsonNode token = responseJson.get("access_token");
        if (token == null || !token.isTextual() || token.textValue().isBlank()) {
            throw new RuntimeException("TPAY oauth missing access_token; status=" + response.statusCode());
        }
        return token.textValue();
    }

}
