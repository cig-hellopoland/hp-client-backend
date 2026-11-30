package pl.hellopoland.service;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import pl.hellopoland.exception.badrequest.BadRequestException;
import pl.hellopoland.config.PagedCollectionConfig;
import pl.hellopoland.config.PartnerPagedCollectionConfig;
import pl.hellopoland.config.SightPagedCollectionConfig;
import pl.hellopoland.config.SightEventPagedCollectionConfig;

import java.util.*;
import java.util.stream.Collectors;

/** Read-only Helpdesk metadata. A catalog link does not change ownership or the ticket supplier. */
@Stateless
@RolesAllowed({"root", "admin", "salesman", "helpdesk_partner_manager",
    "helpdesk_content_manager", "helpdesk_support"})
public class CatalogProviderInfoService {
  @PersistenceContext
  EntityManager em;
  @Inject
  HelpdeskAccessService access;

  public record Provider(String code, String name, String environment) {}
  public record Item(long id, List<Provider> providers) {}

  public List<Item> list(String kind, String ids) {
    Set<Long> requested = parseIds(ids);
    Set<Long> visible = visibleIds(kind, requested);
    if (visible.isEmpty()) return List.of();
    String sources = switch (kind) {
      case "partners" -> """
          select partner_id id, provider_code, environment from external_partner_link where partner_id in (:ids)
          union select id, 'HELLOTICKET', cast(null as varchar) from partner where id in (:ids) and hptid > 0
          union select s.partner_id, o.ticket_provider_code, coalesce(t.environment,l.environment) from sightevent o
            join sight s on s.id=o.sight_id
            left join external_ticket_option t on t.offer_id=o.id and t.provider_code=o.ticket_provider_code
            left join external_offer_link l on l.offer_id=o.id and l.provider_code=o.ticket_provider_code
            where s.partner_id in (:ids) and o.ticket_provider_code is not null
          """;
      case "sights" -> """
          select sight_id id, provider_code, environment from external_venue_link where sight_id in (:ids)
          union select o.sight_id, o.ticket_provider_code, coalesce(t.environment,l.environment) from sightevent o
            left join external_ticket_option t on t.offer_id=o.id and t.provider_code=o.ticket_provider_code
            left join external_offer_link l on l.offer_id=o.id and l.provider_code=o.ticket_provider_code
            where o.sight_id in (:ids) and o.ticket_provider_code is not null
          """;
      case "offers" -> """
          select o.id, o.ticket_provider_code provider_code, coalesce(t.environment,l.environment) environment from sightevent o
            left join external_ticket_option t on t.offer_id=o.id and t.provider_code=o.ticket_provider_code
            left join external_offer_link l on l.offer_id=o.id and l.provider_code=o.ticket_provider_code
            where o.id in (:ids) and o.ticket_provider_code is not null
          """;
      default -> throw new BadRequestException("Nieznany rodzaj rekordu katalogu.");
    };
    @SuppressWarnings("unchecked")
    List<Object[]> rows = em.createNativeQuery("select distinct links.id, links.provider_code, p.display_name, links.environment from ("
        + sources + ") links left join ticket_provider p on p.code=links.provider_code order by links.id, links.provider_code, links.environment")
        .setParameter("ids", visible).getResultList();
    Map<Long, Set<Provider>> result = new LinkedHashMap<>();
    visible.stream().sorted().forEach(id -> result.put(id, new LinkedHashSet<>()));
    for (Object[] row : rows) {
      var providers = result.get(((Number) row[0]).longValue());
      if (providers == null || row[1] == null) continue;
      String code = row[1].toString();
      providers.add(new Provider(code, row[2] == null ? code : row[2].toString(),
          row[3] == null ? null : row[3].toString()));
    }
    return result.entrySet().stream().map(entry -> new Item(entry.getKey(), List.copyOf(entry.getValue()))).toList();
  }

  private Set<Long> visibleIds(String kind, Set<Long> requested) {
    PagedCollectionConfig<?> config;
    String entity;
    switch (kind) {
      case "partners" -> {
        var scope = new PartnerPagedCollectionConfig();
        access.applyPartnerScope(scope);
        config = scope;
        entity = "Partner";
      }
      case "sights" -> {
        var scope = new SightPagedCollectionConfig();
        access.applySightScope(scope);
        config = scope;
        entity = "Sight";
      }
      case "offers" -> {
        var scope = new SightEventPagedCollectionConfig();
        access.applySightEventScope(scope);
        config = scope;
        entity = "SightEvent";
      }
      default -> throw new BadRequestException("Nieznany rodzaj rekordu katalogu.");
    }
    String scope = config.getConditions() == null ? "" : config.getConditions().stream()
        .map(condition -> " and (" + condition + ")").collect(Collectors.joining());
    String joins = kind.equals("offers") ? " left join e.sight s" : "";
    var query = em.createQuery("select e.id from " + entity + " e" + joins + " where e.id in (:requestedIds)" + scope, Long.class)
        .setParameter("requestedIds", requested);
    if (config.getConditions() != null) config.getConditions().forEach(condition -> {
      if (condition.parameters != null) condition.parameters.forEach(query::setParameter);
      else query.setParameter(condition.parameterName, condition.value);
    });
    // Intersect again so no metadata query can include an ID outside the requested batch.
    Set<Long> visible = new HashSet<>(query.getResultList());
    visible.retainAll(requested);
    return visible;
  }

  static Set<Long> parseIds(String raw) {
    if (raw == null || raw.isBlank() || raw.length() > 4200) throw new BadRequestException("Podaj od 1 do 200 ID.");
    String[] parts = raw.split(",", -1);
    if (parts.length > 200) throw new BadRequestException("Podaj najwyżej 200 ID.");
    Set<Long> ids = new LinkedHashSet<>();
    for (String part : parts) {
      if (!part.matches("[1-9][0-9]{0,18}")) throw new BadRequestException("Niepoprawne ID rekordu.");
      try { ids.add(Long.parseLong(part)); }
      catch (NumberFormatException failure) { throw new BadRequestException("Niepoprawne ID rekordu."); }
    }
    return ids;
  }
}
