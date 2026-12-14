package pl.hellopoland.service;

import org.apache.commons.lang3.RandomStringUtils;
import pl.hellopoland.bo.*;
import pl.hellopoland.bo.OrderDetails.Platform;

import jakarta.ejb.LocalBean;
import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import pl.hellopoland.rest.dto.PurchaseSalesRowDTO;
import pl.hellopoland.rest.dto.HelpdeskSalesRowORO;

import java.io.File;
import java.io.IOException;
import java.lang.System.Logger.Level;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Objects;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.List;
import java.util.Optional;
import java.util.Set;


@LocalBean
@Stateless
public class AnalyticsService extends ServiceSuperclass {
  final static String PATH =
      properties.getProperty("dms.root.path") + File.separator + "analitics" + File.separator;
  final static SimpleDateFormat DATE_FORMATER = new SimpleDateFormat("yyyy-MM-dd HH:mm");
  final static BigDecimal HUNDRED = new BigDecimal("100");


  @Inject
  OrderService orderService;

  @Inject
  FileDescriptorService fileDescriptorService;
  @Inject SalesProviderData salesProviders;
  @Inject SalesPurchaseData salesPurchases;

  public File getOrdersCsvFile(Date fromDate, Date toDate) {
    return getOrdersCsvFile(fromDate, toDate, false);
  }

  public File getPartnerOrdersCsvFile(Date fromDate, Date toDate) {
    return getOrdersCsvFile(fromDate, toDate, true);
  }

  private File getOrdersCsvFile(Date fromDate, Date toDate, boolean partnerReport) {
    final File csvFile = fileDescriptorService.createEmptyFileOnDisc(
        PATH + "orders_" + RandomStringUtils.randomAlphanumeric(10) + ".csv");
    // csv file header:
    writeOrdersCsvRow(csvFile.toPath(), partnerReport, "NR ZAMÓWIENIA", "DATA ZAKUPU",
        "DATA WYDARZENIA", "NAZWA OFERTY", "NAZWA BILETU", "NAZWA UŻYTKOWNIKA",
        "ADRES EMAIL", "CENA BRUTTO BILETU", "PROMOCJA", "LICZBA SPRZEDANYCH BILETÓW",
        "WARTOŚĆ SPRZEDANYCH BILETÓW", "STATUS ZAMÓWIENIA",
        "ID PARTNERA HP", "NAZWA PARTNERA", "AFILIACJA", "PROWIZJA", "TELEFON",
        "PLATFORMA", "ZALOGOWANY", "FAKTURA",
        "KLUCZ ZAKUPU", "TRYB ZAKUPU", "WSPÓLNY ZAKUP HP", "STATUS ZAKUPU",
        "WARTOŚĆ CAŁEGO ZAKUPU HP (RAZ)", "WPŁATA CAŁEGO ZAKUPU HP (RAZ)",
        "STATUS WPŁATY", "DATA WPŁATY", "ZAKRES DANYCH WPŁATY");

    var orders = getOrdersInCurrentUserHelpdeskScope(fromDate, toDate, null);
    Set<Long> promotionalEntryIds = getPromotionalEntryIds(orders);
    var purchases = salesPurchases.details(orders.stream().map(e -> e.getDateEntry().getSightEntry().getOrder().getId()).toList());
    boolean fullScope = !partnerReport && fullPurchaseScope(null);
    Set<String> seenPurchases = new HashSet<>();
    Map<Order,Integer> totals = new HashMap<>();
    for (OrderEntry entry : orders) totals.merge(entry.getDateEntry().getSightEntry().getOrder(),entry.getSum(),Math::addExact);
    totals.replaceAll((order,visibleTotal) -> order.getEntries() == null || order.getEntries().isEmpty()
        ? visibleTotal : order.getEntries().stream().mapToInt(OrderSightEntry::getSum).sum());
    for (OrderEntry oe : orders) {
      OrderDateEntry dateEntry = oe.getDateEntry();
      OrderSightEntry sightEntry = dateEntry.getSightEntry();
      SightEvent sightEvent = sightEntry.getSightEvent();
      Partner partner = sightEvent.getPartner();
      Order order = sightEntry.getOrder();
      OrderDetails oDetails = order.getDetails();
      BigDecimal commissionPercent = partner.getCommission();
      Platform platform = oDetails.getPlatform();
      BigDecimal commission = calculateCommission(commissionPercent, oe);
      var source = order.getId() == null ? null : purchases.get(order.getId());
      Integer orderTotal = order.getPurchaseId() != null && source != null && source.partTotalMinor() != null
          ? source.partTotalMinor() : totals.get(order);
      var purchase = SalesPurchaseData.fields(order,source,orderTotal,fullScope);
      boolean firstPurchaseRow = seenPurchases.add(purchase.purchaseKey);
      Date purchaseDate = order.getPurchaseId() != null && source != null && source.createdAt() != null
          ? Date.from(source.createdAt()) : order.getDate();

      writeOrdersCsvRow(
          csvFile.toPath(),
          partnerReport,
          order.getHash(),
          DATE_FORMATER.format(purchaseDate),
          DATE_FORMATER.format(dateEntry.getDate()),
          sightEvent.getName(),
          oe.getName(),
          oDetails.getFirstName() + " " + oDetails.getLastName(),
          oDetails.getEmail(),
          formatTicketAmount(oe.getRealPrice()),
          isPromotional(oe, promotionalEntryIds) ? "Tak" : "Nie",
          String.valueOf(oe.getQuantity()),
          formatTicketAmount(oe.getSum()),
          getOrderStatusLabel(order.getStatus()),
          String.valueOf(partner.getId()),
          partner.getName(),
          oe.getPartnerAffiliateCode() != null ? "afiliacja" : "",
          String.valueOf(commission).replace(".", ","),
          oDetails.getPhone(),
          platform != null ? platform.name() : Platform.UNKNOWN.name(),
          String.valueOf(oDetails.isUserLogged()),
          String.valueOf(Boolean.TRUE.equals(oDetails.getInvoice())),
          purchase.purchaseKey, purchase.purchaseType, empty(purchase.purchaseHash), empty(purchase.purchaseState),
          firstPurchaseRow ? formatNullableAmount(purchase.purchaseTotalMinor) : "",
          firstPurchaseRow ? formatNullableAmount(purchase.purchasePaidMinor) : "",
          purchase.paymentState, purchase.purchasePaidAt == null ? "" : DATE_FORMATER.format(purchase.purchasePaidAt),
          purchase.paymentScope
      );
    }
    return csvFile;
  }

  private void writeOrdersCsvRow(Path path, boolean partnerReport, String... values) {
    // Keep the 12 historical partner columns and append only the public/scoped purchase fields.
    if (!partnerReport) { writeCsvRow(path,values); return; }
    var selected = new String[12 + values.length - 20];
    System.arraycopy(values,0,selected,0,12);
    System.arraycopy(values,20,selected,12,values.length-20);
    writeCsvRow(path,selected);
  }

  private static String empty(String value) { return value == null ? "" : value; }
  private String formatNullableAmount(Integer value) { return value == null ? "" : formatTicketAmount(value); }

  private String formatTicketAmount(int amountInGrosze) {
    return BigDecimal.valueOf(amountInGrosze, 2).toPlainString().replace('.', ',');
  }

  private Set<Long> getPromotionalEntryIds(List<OrderEntry> entries) {
    List<Long> ids = entries.stream().map(OrderEntry::getId).filter(Objects::nonNull)
        .distinct().collect(Collectors.toList());
    Set<Long> promotionalIds = new HashSet<>();
    for (int start = 0; start < ids.size(); start += 500) {
      // Retain historical promotion information, including cancelled orders.
      promotionalIds.addAll(em.createQuery(
          "select distinct redemption.orderEntry.id from PromotionCodeRedemption redemption "
              + "where redemption.orderEntry.id in :entryIds", Long.class)
          .setParameter("entryIds", ids.subList(start, Math.min(start + 500, ids.size())))
          .getResultList());
    }
    return promotionalIds;
  }

  private boolean isPromotional(OrderEntry entry, Set<Long> promotionalEntryIds) {
    return entry.getDiscount() != null || promotionalEntryIds.contains(entry.getId());
  }

  private String getOrderStatusLabel(Order.Status status) {
    if (status == null) {
      return "Nieznany";
    }
    return switch (status) {
      case NEW -> "Nowe";
      case CONFIRMED -> "Potwierdzone";
      case PROBLEM -> "Problem";
      case CANCELLED -> "Anulowane";
    };
  }

  BigDecimal calculateCommission(BigDecimal commissionPercent, OrderEntry oe) {
    if (commissionPercent == null) {
      return new BigDecimal(0);
    }
    var originalTotal = new BigDecimal(oe.getUnitPrice() * oe.getQuantity());
    BigDecimal commissionVal =
        originalTotal.multiply(commissionPercent).divide(HUNDRED).setScale(2,
            RoundingMode.HALF_EVEN);
    if (oe.getDiscount() != null && oe.getDiscount().getHplPart() != null) {
      commissionVal = commissionVal.subtract(new BigDecimal(oe.getDiscount().getHplPart()));
    }
    commissionVal = commissionVal.divide(HUNDRED);
    return commissionVal;
  }

  private void writeCsvRow(Path path, String... strings) {
    try (var writer =
        Files.newBufferedWriter(path, StandardCharsets.UTF_8,
            StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
      // Excel uses the BOM to recognize UTF-8 when opening a CSV directly.
      if (Files.size(path) == 0) {
        writer.write('\uFEFF');
      }
      for (int i = 0; i < strings.length; i++) {
        if (i > 0) writer.append(';');
        writer.append(strings[i]);
      }
      writer.newLine();
    } catch (IOException e) {
      logger.log(Level.ERROR, e.getLocalizedMessage());
    }
  }
    public Object getSales(Date fromDate, Date toDate) {

        var entries = getOrdersInCurrentUserHelpdeskScope(fromDate, toDate, null);
        var purchases = salesPurchases.details(entries.stream().map(e -> e.getDateEntry().getSightEntry().getOrder().getId()).toList());
        boolean fullScope = fullPurchaseScope(null);

        return entries.stream()
                .collect(Collectors.groupingBy(oe -> {
                    OrderDateEntry dateEntry = oe.getDateEntry();
                    OrderSightEntry sightEntry = dateEntry.getSightEntry();
                    return sightEntry.getOrder();
                }))
                .values()
                .stream()
                .map(orderEntries -> {

                    OrderEntry oe = orderEntries.get(0);

                    OrderDateEntry dateEntry = oe.getDateEntry();
                    OrderSightEntry sightEntry = dateEntry.getSightEntry();
                    Order order = sightEntry.getOrder();
                    OrderDetails oDetails = order.getDetails();
                    SightEvent sightEvent = sightEntry.getSightEvent();

                    var source = order.getId() == null ? null : purchases.get(order.getId());
                    var purchase = SalesPurchaseData.fields(order,source,
                        orderEntries.stream().mapToInt(OrderEntry::getSum).sum(),fullScope);
                    Date purchaseDate = order.getPurchaseId() != null && source != null && source.createdAt() != null
                        ? Date.from(source.createdAt()) : order.getDate();
                    return new PurchaseSalesRowDTO(
                            order.getId(),
                            purchaseDate,
                            dateEntry.getDate(),                      // data wydarzenia
                            oDetails.getFirstName() + " " + oDetails.getLastName(),
                            oDetails.getEmail(),
                            order.getStatus().name(),
                            order.getHash(),

                            sightEvent.getName(),                     // wydarzenie
                            sightEvent.getSight() != null
                                    ? sightEvent.getSight().getName()
                                    : "-", purchase
                    );
                })
                .collect(Collectors.toList());
    }

    public List<HelpdeskSalesRowORO> getSales(Date fromDate, Date toDate, Long partnerId) {
        return getSales(fromDate, toDate, partnerId, null, null, false);
    }

    public List<SalesProviderData.Provider> getSalesProviders() { return salesProviders.providers(); }

    public List<HelpdeskSalesRowORO> getSales(Date fromDate, Date toDate, Long partnerId,
        String providerCode, String environment, boolean issuedOnly) {
        var providers = salesProviders.providers().stream().collect(Collectors.toMap(
            SalesProviderData.Provider::code, SalesProviderData.Provider::displayName));
        if (providerCode != null && !providerCode.isBlank() && !providers.containsKey(providerCode)) {
            throw new pl.hellopoland.exception.badrequest.BadRequestException("Nieznany dostawca biletów.");
        }
        if (environment != null && !environment.isBlank()
            && !environment.matches("[A-Za-z0-9_-]{1,32}")) {
            throw new pl.hellopoland.exception.badrequest.BadRequestException("Nieznane środowisko dostawcy.");
        }
        var orders = getOrdersInCurrentUserHelpdeskScope(fromDate, toDate, partnerId);
        var metadata = salesProviders.details(orders.stream().map(OrderEntry::getId).filter(Objects::nonNull).toList());
        var purchases = salesPurchases.details(orders.stream().map(e -> e.getDateEntry().getSightEntry().getOrder().getId()).toList());
        Map<Long, Integer> orderValues = new HashMap<>();
        Map<Long,Integer> scopedValues = new HashMap<>();
        orders.forEach(e -> scopedValues.merge(e.getDateEntry().getSightEntry().getOrder().getId(),e.getSum(),Math::addExact));
        boolean scopedReport = hasReportScope(partnerId);
        // A purchase reference grants access to the customer's aggregate status, including other partners.
        boolean showPurchaseReference = fullPurchaseScope(partnerId);

        return orders.stream()
                .map(oe -> {
                    OrderDateEntry dateEntry = oe.getDateEntry();
                    OrderSightEntry sightEntry = dateEntry.getSightEntry();
                    SightEvent sightEvent = sightEntry.getSightEvent();
                    Order order = sightEntry.getOrder();
                    OrderDetails details = order.getDetails();
                    var purchase = order.getId() == null ? null : purchases.get(order.getId());
                    Integer orderValue;
                    if (scopedReport) orderValue = scopedValues.get(order.getId());
                    else if (order.getPurchaseId() != null && purchase != null && purchase.partTotalMinor() != null)
                        orderValue = purchase.partTotalMinor();
                    else orderValue = orderValues.computeIfAbsent(order.getId(), id -> order.getEntries()
                        .stream().mapToInt(OrderSightEntry::getSum).sum());

                    String customerName = null;
                    if (details != null) {
                        String firstName = details.getFirstName() != null ? details.getFirstName() : "";
                        String lastName = details.getLastName() != null ? details.getLastName() : "";
                        customerName = (firstName + " " + lastName).trim();
                    }

                    var row = new HelpdeskSalesRowORO(
                            order.getId(),
                            order.getDate(),
                            dateEntry.getDate(),
                            customerName,
                            details != null ? details.getEmail() : null,
                            order.getStatus() != null ? order.getStatus().name() : null,
                            order.getHash(),
                            sightEvent != null ? sightEvent.getName() : null,
                            sightEvent != null && sightEvent.getSight() != null ? sightEvent.getSight().getName() : null,
                            oe.getRealPrice(),
                            oe.getName(),
                            oe.getQuantity(),
                            orderValue
                    );
                    row.orderEntryId = oe.getId();
                    SalesPurchaseData.copy(row,SalesPurchaseData.fields(order,purchase,row.orderValue,showPurchaseReference));
                    if (order.getPurchaseId() != null && purchase != null && purchase.createdAt() != null)
                        row.purchaseDate = Date.from(purchase.createdAt());
                    row.entryValue = oe.getSum();
                    var source = oe.getId() == null ? null : metadata.get(oe.getId());
                    // Unmarked orders without an external checkout use the original legacy HT route.
                    row.ticketProviderCode = order.getTicketProviderCode() != null ? order.getTicketProviderCode()
                        : source != null ? source.code() : TicketProvider.HELLOTICKET;
                    row.ticketProviderName = providers.getOrDefault(row.ticketProviderCode, row.ticketProviderCode);
                    if (source != null && row.ticketProviderCode.equals(source.code())) {
                        row.providerEnvironment = source.environment();
                        row.providerOrderRef = source.orderRef();
                        row.providerState = source.state();
                        row.providerOrderValue = source.cost() == null ? null : source.cost().toPlainString();
                        row.issuedTicketQuantity = source.issued();
                        row.providerCancelledTicketQuantity = source.cancelled();
                        row.refundedTicketQuantity = source.refunded();
                        row.refundedValue = source.refundedMinor();
                    } else if (source != null) row.providerState = "PROVIDER_MISMATCH";
                    else if (!TicketProvider.HELLOTICKET.equals(row.ticketProviderCode)) row.providerState = "MISSING_CHECKOUT";
                    return row;
                })
                .filter(row -> providerCode == null || providerCode.isBlank() || providerCode.equals(row.ticketProviderCode))
                .filter(row -> environment == null || environment.isBlank()
                    || ("unknown".equals(environment) ? row.providerEnvironment == null : environment.equals(row.providerEnvironment)))
                .filter(row -> !issuedOnly || (TicketProvider.HELLOTICKET.equals(row.ticketProviderCode)
                    ? "CONFIRMED".equals(row.status) : row.issuedTicketQuantity != null && row.issuedTicketQuantity > 0))
                .collect(Collectors.toList());
    }

    public List<TicketCopyLookup.Result> previewTickets(TicketCopyLookup.Request request) {
        return lookupTickets(request).stream().map(TicketCopyLookup.Match::preview).toList();
    }

    public String selectedTicketOrder(TicketCopyLookup.Request request) {
        return TicketCopyLookup.selectedHash(lookupTickets(request), request.orderId);
    }

    private List<TicketCopyLookup.Match> lookupTickets(TicketCopyLookup.Request request) {
        if (!fullPurchaseScope(null)) {
            throw new pl.hellopoland.exception.conflict.ConflictingException(
                "Wyszukiwanie wymaga pełnego dostępu do zakupów. Użyj tabeli Ostatnia sprzedaż.");
        }
        return TicketCopyLookup.find(em, request);
    }

    private boolean fullPurchaseScope(Long partnerId) {
        User user = getLoggedUser();
        return partnerId == null && user != null && user.getPartner() == null
            && (user.getAllowedHelpdeskPartners() == null || user.getAllowedHelpdeskPartners().isEmpty())
            && (user.getAllowedHelpdeskSights() == null || user.getAllowedHelpdeskSights().isEmpty())
            && (user.hasRole(UserRole.Role.ROOT) || user.hasRole(UserRole.Role.ADMIN)
                || user.hasRole(UserRole.Role.HELPDESK_SUPPORT));
    }

    private boolean hasReportScope(Long partnerId) {
        User user = getLoggedUser();
        return partnerId != null || user != null && (user.getPartner() != null
            || user.getAllowedHelpdeskPartners() != null && !user.getAllowedHelpdeskPartners().isEmpty()
            || user.getAllowedHelpdeskSights() != null && !user.getAllowedHelpdeskSights().isEmpty());
    }

    private List<OrderEntry> getOrdersInCurrentUserHelpdeskScope(Date fromDate, Date toDate,
        Long requestedPartnerId) {
        User user = getLoggedUser();
        Partner loggedPartner = user != null ? user.getPartner() : null;
        List<OrderEntry> orders = orderService.getOrdersInDateRange(fromDate, toDate, loggedPartner);

        if (user == null || loggedPartner != null) {
            return orders;
        }

        return orders.stream()
            .filter(oe -> isOrderEntryInRequestedPartner(oe, requestedPartnerId))
            .filter(oe -> isOrderEntryInHelpdeskScope(oe, user))
            .collect(Collectors.toList());
    }

    private boolean isOrderEntryInRequestedPartner(OrderEntry oe, Long requestedPartnerId) {
        if (requestedPartnerId == null) {
            return true;
        }
        return Optional.ofNullable(getOrderEntryPartner(oe))
            .map(Partner::getId)
            .filter(requestedPartnerId::equals)
            .isPresent();
    }

    private boolean isOrderEntryInHelpdeskScope(OrderEntry oe, User user) {
        if (user.hasRole(UserRole.Role.ADMIN)
            || user.hasRole(UserRole.Role.ROOT)
            || user.hasRole(UserRole.Role.SALESMAN)) {
            return true;
        }

        Set<Partner> allowedPartners = user.getAllowedHelpdeskPartners();
        Set<Sight> allowedSights = user.getAllowedHelpdeskSights();
        boolean hasPartnerScope = allowedPartners != null && !allowedPartners.isEmpty();
        boolean hasSightScope = allowedSights != null && !allowedSights.isEmpty();

        if (!hasPartnerScope && !hasSightScope) {
            return true;
        }

        Partner partner = getOrderEntryPartner(oe);
        Sight sight = getOrderEntrySight(oe);
        boolean partnerAllowed = !hasPartnerScope || (partner != null
            && allowedPartners.stream().anyMatch(allowed -> allowed.getId().equals(partner.getId())));
        boolean sightAllowed = !hasSightScope || (sight != null
            && allowedSights.stream().anyMatch(allowed -> allowed.getId().equals(sight.getId())));

        return partnerAllowed && sightAllowed;
    }

    private Partner getOrderEntryPartner(OrderEntry oe) {
        OrderSightEntry sightEntry = oe.getDateEntry().getSightEntry();
        SightEvent sightEvent = sightEntry.getSightEvent();
        return sightEvent != null ? sightEvent.getPartner() : null;
    }

    private Sight getOrderEntrySight(OrderEntry oe) {
        OrderSightEntry sightEntry = oe.getDateEntry().getSightEntry();
        SightEvent sightEvent = sightEntry.getSightEvent();
        return sightEvent != null ? sightEvent.getSight() : null;
    }

}
