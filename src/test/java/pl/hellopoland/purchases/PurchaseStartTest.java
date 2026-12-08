package pl.hellopoland.purchases;

import jakarta.persistence.*;
import org.junit.Test;
import pl.hellopoland.bo.*;
import pl.hellopoland.externaltickets.*;
import pl.hellopoland.rest.JsonbConfig;
import pl.hellopoland.rest.dto.OrderIRO;
import pl.hellopoland.service.OrderService;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.*;
import static org.junit.Assert.*;

public class PurchaseStartTest {
  @Test public void mixedPayloadCreatesOnlySupplierRecordsAndReplaysTheSamePurchase() {
    var request = JsonbConfig.getInstance().fromJson("""
        {"requestKey":"77dd0900-800a-4cc7-904a-ce375fb512d9","acceptsTerms":true,
          "details":{"firstName":"Jan","lastName":"Test","email":"fixture@example.test","platform":"WEB"},
          "entries":[{"id":3479,"date":"2027-01-02T00:00","quantity":1,"price":2000},
            {"ticketRef":"11111111-1111-4111-8111-111111111111","quantity":1,"price":1100,
              "selectedPlaces":["seat"],"acceptedRegulations":{"rule":"version"}},
            {"ticketRef":"22222222-2222-4222-8222-222222222222","quantity":1,"price":500}]}
        """, PurchaseRequest.class);
    var service = new Start();
    String previous = Start.configure("40");
    try {
      var first = service.start(request);
      assertEquals(3600,first.totalMinor()); assertEquals("PREPARING",first.checkoutStatus());
      assertNull(first.redirectUrl()); assertEquals(3,first.parts().size());
      assertEquals(List.of("HELLOTICKET","BILEDO","NEXT"), first.parts().stream().map(PurchaseTransactions.Part::provider).toList());
      assertEquals(2,service.keys.size()); assertNotEquals(service.keys.get(0),service.keys.get(1));
      assertEquals(first.purchaseHash(),service.start(request).purchaseHash());
      assertEquals(3,service.children.size()); assertEquals(2,service.keys.size());
    } finally { Start.configure(previous); }
  }

  private static class Start extends PurchaseTransactions {
    Purchase purchase; List<PurchasePart> parts=new ArrayList<>();
    List<Order> children=new ArrayList<>(); List<UUID> keys=new ArrayList<>();
    static String configure(String value) {
      String old=properties.getProperty("shared.checkout.helloticketHoldMinutes");
      if(value==null)properties.remove("shared.checkout.helloticketHoldMinutes");
      else properties.setProperty("shared.checkout.helloticketHoldMinutes",value);
      return old;
    }
    @Override public User getLoggedUser() { return null; }
    Order child(UUID parent,String provider) {
      var child=new Order();child.setId((long)children.size()+1);child.setPurchaseId(parent);child.setTicketProviderCode(provider);children.add(child);return child;
    }
    Start() {
      em=(EntityManager)Proxy.newProxyInstance(EntityManager.class.getClassLoader(),new Class[]{EntityManager.class},(p,m,a)->{
        if(m.getName().equals("flush"))return null;
        if(m.getName().equals("persist")) {
          if(a[0] instanceof Purchase root)purchase=root;
          else parts.add((PurchasePart)a[0]);
          return null;
        }
        if(m.getName().equals("find") && a[0]==Order.class)return children.stream().filter(o->o.getId().equals(a[1])).findFirst().orElseThrow();
        if(m.getName().equals("createQuery")) {
          String sql=a[0].toString();var params=new HashMap<String,Object>();
          return Proxy.newProxyInstance(TypedQuery.class.getClassLoader(),new Class[]{TypedQuery.class},(q,op,args)->{
            if(op.getName().equals("setParameter")){params.put(args[0].toString(),args[1]);return q;}
            if(op.getName().equals("getResultStream"))return purchase==null?java.util.stream.Stream.empty():java.util.stream.Stream.of(purchase);
            if(op.getName().equals("getResultList"))return parts;
            if(op.getName().equals("getSingleResult") && sql.contains("from Order"))return children.stream().filter(o->o.getHash().equals(params.get("hash"))).findFirst().orElseThrow();
            throw new AssertionError(op);
          });
        }
        throw new AssertionError(m);
      });
      orders=new OrderService(){
        @Override public Order prepareForPurchase(OrderIRO input,UUID parent){assertEquals(1,input.entries.size());assertEquals(Long.valueOf(3479),input.entries.getFirst().id);return child(parent,"HELLOTICKET");}
        @Override public int purchaseTotal(long id){return id==1?2000:id==2?1100:500;}
      };
      external=new ExternalCheckoutTransactions(){
        @Override public CheckoutView startForPurchase(ExternalCheckoutRequest input,UUID parent){
          keys.add(input.requestKey); assertTrue(input.acceptsTerms);
          String provider=keys.size()==1?"BILEDO":"NEXT";
          if(keys.size()==1){assertEquals(List.of("seat"),input.selectedPlaces);assertEquals(Map.of("rule","version"),input.acceptedRegulations);}
          return new CheckoutView(child(parent,provider).getHash(),"QUOTE",null);
        }
        @Override public PurchasePartView purchasePart(long id){return new PurchasePartView(children.get((int)id-1).getTicketProviderCode(),"sandbox","QUOTE",id==2?1100:500,Instant.now().plusSeconds(2400),null);}
      };
    }
  }
}
