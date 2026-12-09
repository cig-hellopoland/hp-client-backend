package pl.hellopoland.service;

import jakarta.persistence.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import pl.hellopoland.bo.*;
import pl.hellopoland.rest.dto.HelpdeskSalesRowORO;
import java.io.*;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.time.Instant;
import java.util.*;
import static org.junit.Assert.*;

public class AnalyticsSharedPurchaseTest {
  @Rule public TemporaryFolder folder = new TemporaryFolder();
  private final UUID parent=UUID.randomUUID();
  private final User user=new User(UserRole.Role.ADMIN);
  private final Partner partner=new Partner();
  private final List<OrderEntry> entries=new ArrayList<>();
  private final Map<Long,SalesPurchaseData.Details> purchases=new HashMap<>();
  private AnalyticsService service;

  @Before public void setup() {
    partner.setId(1L);partner.setName("Partner");
    var ht=order(1,"HELLOTICKET",Order.Status.CONFIRMED);
    var biledo=order(2,"BILEDO",Order.Status.PROBLEM);
    entries.add(entry(ht,11,2000,2));entries.add(entry(ht,12,2000,1));entries.add(entry(biledo,13,4000,1));
    var created=Instant.parse("2026-12-09T10:00:00Z");
    purchases.put(1L,new SalesPurchaseData.Details(parent,created,10000,"REVIEW",10000,created.plusSeconds(60),true,false,6000));
    purchases.put(2L,new SalesPurchaseData.Details(parent,created,10000,"REVIEW",10000,created.plusSeconds(60),true,true,4000));
    service=new AnalyticsService(){@Override public User getLoggedUser(){return user;}};
    service.orderService=new OrderService(){
      @Override public List<OrderEntry> getOrdersInDateRange(Date from,Date to,Partner scoped){
        return entries;
      }
    };
    service.salesPurchases=new SalesPurchaseData(){@Override public Map<Long,Details> details(Collection<Long> ids){
      assertTrue(ids.stream().allMatch(id->id==1 || id==2));return purchases;
    }};
    service.salesProviders=new SalesProviderData(){
      @Override public List<Provider> providers(){return List.of(new Provider("HELLOTICKET","HP"),new Provider("BILEDO","Biledo"));}
      @Override public Map<Long,Details> details(Collection<Long> ids){return Map.of();}
    };
    service.fileDescriptorService=new FileDescriptorService(){@Override public File createEmptyFileOnDisc(String path){
      try{return folder.newFile();}catch(IOException e){throw new AssertionError(e);}
    }};
    service.em=(EntityManager)Proxy.newProxyInstance(EntityManager.class.getClassLoader(),new Class[]{EntityManager.class},(p,m,a)->{
      if(m.getName().equals("createQuery"))return Proxy.newProxyInstance(TypedQuery.class.getClassLoader(),new Class[]{TypedQuery.class},
          (q,op,args)->op.getName().equals("getResultList")?List.of():q);
      throw new AssertionError(m);
    });
  }

  @Test public void mixedPurchaseKeepsOneIdentityAndOnePaymentSnapshotAcrossAllSupplierLines() {
    var rows=rows(null);
    assertEquals(3,rows.size());assertEquals(1,rows.stream().map(r->r.purchaseKey).distinct().count());
    assertEquals(List.of(6000,6000,4000),rows.stream().map(r->r.orderValue).toList());
    for(var row:rows){assertEquals(parent.toString(),row.purchaseHash);assertEquals(Integer.valueOf(10000),row.purchasePaidMinor);
      assertEquals("ACCEPTED",row.paymentState);assertEquals("REVIEW",row.purchaseState);
      assertEquals(Date.from(purchases.get(1L).createdAt()),row.purchaseDate);}
    var filtered=service.getSales(new Date(),new Date(),null,"BILEDO",null,false);
    assertEquals(1,filtered.size());assertEquals(Integer.valueOf(10000),filtered.getFirst().purchasePaidMinor);
    assertEquals(Integer.valueOf(4000),filtered.getFirst().entryValue);
  }

  @Test public void scopedSupportAndPartnerFiltersNeverDiscloseTheWholeMixedPaymentOrCapability() {
    user.setRoles(new User(UserRole.Role.HELPDESK_SUPPORT).getRoles());
    for(boolean scopeByUser:List.of(true,false)){
      if(scopeByUser)user.setAllowedHelpdeskPartners(Set.of(partner));
      var rows=rows(scopeByUser?null:1L);
      for(var row:rows){assertEquals("SCOPED",row.paymentScope);assertNull(row.purchaseHash);
        assertNull(row.purchasePaidMinor);assertNull(row.purchaseTotalMinor);assertFalse(row.purchaseKey.contains(parent.toString()));}
      assertEquals(1,rows.stream().map(r->r.purchaseKey).distinct().count());
      String json=pl.hellopoland.rest.JsonbConfig.getInstance().toJson(rows);
      assertFalse(json.contains(parent.toString()));assertFalse(json.contains("\"purchasePaidMinor\":10000"));
      user.setAllowedHelpdeskPartners(Set.of());
    }
  }

  @Test public void partnerApiKeepsItsOriginalRowsAndAddsOnlyScopedPurchaseMetadata() {
    user.setPartner(partner);
    var result=(List<?>)service.getSales(new Date(),new Date());
    assertEquals(2,result.size());
    String json=pl.hellopoland.rest.JsonbConfig.getInstance().toJson(result);
    assertTrue(json.contains("\"purchase\":"));assertTrue(json.contains("\"purchaseKey\":"));
    assertFalse(json.contains(parent.toString()));assertFalse(json.contains("\"purchasePaidMinor\":10000"));
  }

  @Test public void zeroValueSharedPurchasesCanBeReportedWithoutInventingATpayPayment() {
    var shared=order(1,"HELLOTICKET",Order.Status.CONFIRMED);
    var fields=SalesPurchaseData.fields(shared,new SalesPurchaseData.Details(parent,Instant.now(),0,"ISSUED",null,null,true,false,0),0,true);
    assertEquals("FREE",fields.paymentState);assertEquals(Integer.valueOf(0),fields.purchasePaidMinor);
  }

  @Test public void oldConfirmedHtDoesNotInventAReceivedPaymentAndFreeOrdersRemainZero() {
    var legacy=order(2,"HELLOTICKET",Order.Status.CONFIRMED);legacy.setPurchaseId(null);
    var fields=SalesPurchaseData.fields(legacy,null,6000,true);
    assertEquals("order:2",fields.purchaseKey);assertEquals("LEGACY_UNKNOWN",fields.paymentState);
    assertNull(fields.purchasePaidMinor);assertEquals(Integer.valueOf(6000),fields.purchaseTotalMinor);
    fields=SalesPurchaseData.fields(legacy,null,0,true);
    assertEquals("FREE",fields.paymentState);assertEquals(Integer.valueOf(0),fields.purchasePaidMinor);
  }

  @Test public void scopedOrderValueDoesNotExposeAnotherPartnersTicketsInsideTheSameHtChild() {
    var child=entries.getFirst().getDateEntry().getSightEntry().getOrder();
    var foreign=entry(child,14,3000,1);var foreignPartner=new Partner();foreignPartner.setId(2L);
    foreign.getDateEntry().getSightEntry().getSightEvent().setPartner(foreignPartner);entries.add(foreign);
    user.setRoles(new User(UserRole.Role.HELPDESK_SUPPORT).getRoles());
    user.setAllowedHelpdeskPartners(Set.of(partner));
    var rows=rows(null);assertEquals(3,rows.size());
    assertEquals(Integer.valueOf(6000),rows.getFirst().orderValue);assertNull(rows.getFirst().purchasePaidMinor);
  }

  @Test public void missingParentOrPartCannotSilentlyBecomeALegacyPurchase() {
    var shared=order(1,"HELLOTICKET",Order.Status.CONFIRMED);
    var fields=SalesPurchaseData.fields(shared,null,6000,true);
    assertEquals("SHARED",fields.purchaseType);assertEquals("MISSING",fields.paymentScope);assertNull(fields.purchasePaidMinor);
    assertEquals(SalesPurchaseData.fields(shared,purchases.get(1L),6000,true).purchaseKey,fields.purchaseKey);
  }

  @Test public void legacyCsvWritesTheWholePaymentAndPurchaseValueOnlyOnceAndMasksPartnerExports() throws Exception {
    var lines=Files.readAllLines(service.getOrdersCsvFile(new Date(),new Date()).toPath());
    var header=Arrays.asList(lines.getFirst().replace("\uFEFF","").split(";",-1));
    int paid=header.indexOf("WPŁATA CAŁEGO ZAKUPU HP (RAZ)");int total=header.indexOf("WARTOŚĆ CAŁEGO ZAKUPU HP (RAZ)");
    assertEquals("100,00",lines.get(1).split(";",-1)[paid]);assertEquals("100,00",lines.get(1).split(";",-1)[total]);
    assertEquals("",lines.get(2).split(";",-1)[paid]);assertEquals("",lines.get(3).split(";",-1)[paid]);
    var partnerLines=Files.readAllLines(service.getPartnerOrdersCsvFile(new Date(),new Date()).toPath());
    assertFalse(String.join("\n",partnerLines).contains(parent.toString()));
    var partnerHeader=Arrays.asList(partnerLines.getFirst().replace("\uFEFF","").split(";",-1));
    assertFalse(partnerHeader.contains("TELEFON"));
    assertEquals("",partnerLines.get(1).split(";",-1)[partnerHeader.indexOf("WPŁATA CAŁEGO ZAKUPU HP (RAZ)")]);
  }

  private List<HelpdeskSalesRowORO> rows(Long partnerId){return service.getSales(new Date(),new Date(),partnerId);}
  private Order order(long id,String provider,Order.Status status){var o=new Order();o.setId(id);o.setPurchaseId(parent);o.setTicketProviderCode(provider);o.setStatus(status);
    o.setEntries(new ArrayList<>());
    var details=new OrderDetails();details.setFirstName("Jan");details.setLastName("Test");details.setEmail("fixture@example.test");o.setDetails(details);return o;}
  private OrderEntry entry(Order order,long id,int price,int qty){
    var event=new SightEvent();event.setPartner(partner);event.setName("Oferta");
    var se=new OrderSightEntry();se.setOrder(order);se.setSightEvent(event);
    var de=new OrderDateEntry();de.setSightEntry(se);de.setDate(new Date());
    var entry=new OrderEntry();entry.setId(id);entry.setUnitPrice(price);entry.setQuantity(qty);entry.setName("Normalny");entry.setDateEntry(de);
    de.setEntries(List.of(entry));se.setEntries(List.of(de));
    var group=new ArrayList<>(order.getEntries());group.add(se);order.setEntries(group);return entry;
  }
}
