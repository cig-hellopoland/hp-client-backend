package pl.hellopoland.purchases;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.*;
import jakarta.inject.Inject;
import pl.hellopoland.security.JwtVerificator;
import pl.hellopoland.util.PaymentUtils;

@Stateless
@PermitAll
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class PurchaseService {
  @Inject PurchaseTransactions transactions;
  @Inject JwtVerificator signatures;

  public PurchaseTransactions.View start(PurchaseRequest request) {
    try { return transactions.start(request); }
    catch (RuntimeException failure) {
      // A concurrent request may have committed the same key. Never repeat supplier work here.
      var previous = transactions.existing(request);
      if (previous != null) return previous;
      throw failure;
    }
  }

  public PurchaseTransactions.View status(String hash) { return transactions.status(hash); }

  public boolean ack(String hash, String body, String signature) {
    try {
      if (!signatures.verify(signature, body)) return false;
      var values = PaymentUtils.queryToMap(body);
      boolean success = "true".equalsIgnoreCase(values.get("tr_status"));
      if (!success && !"chargeback".equals(values.get("tr_status"))) return false;
      // The transaction must commit before TRUE is returned to TPay.
      return transactions.notification(hash, success, values);
    } catch (Exception failure) {
      System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
          "Shared purchase callback rejected ({0})", failure.getClass().getSimpleName());
      return false;
    }
  }
}
