package pl.hellopoland.service.api.market;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import pl.hellopoland.bo.*;
import pl.hellopoland.config.CategoryPagedCollectionConfig;
import pl.hellopoland.config.SightEventPagedCollectionConfig;
import pl.hellopoland.config.TagPagedCollectionConfig;
import pl.hellopoland.dto.FilterDTO;
import pl.hellopoland.dto.FilterPriceEntryDTO;
import pl.hellopoland.dto.SearchResultDTO;
import pl.hellopoland.dto.SightDTO;
import pl.hellopoland.dto.SightEventDTO;
import pl.hellopoland.dto.TagDTO;
import pl.hellopoland.enums.LanguageVersion;
import pl.hellopoland.service.*;
import pl.hellopoland.util.DtoMapper;
import pl.hellopoland.util.PagedEntityCollection;

import java.text.Collator;
import java.util.*;
import java.util.stream.Collectors;

import static java.util.stream.Collectors.*;

@Stateless
public class SearchServiceMarketAPI {

  @Inject
  SightEventService seService;
  @Inject
  TranslationService tService;
  @Inject
  CategoryService catService;
  @Inject
  TagService tagService;
  @Inject
  UserService userService;
  @Inject
  SightService sightService;

  private List<FilterPriceEntryDTO> predefinedPriceFilters;

  public SearchServiceMarketAPI() {
    predefinedPriceFilters = new ArrayList<>();
    predefinedPriceFilters.add(new FilterPriceEntryDTO(0, 2000));
    predefinedPriceFilters.add(new FilterPriceEntryDTO(2000, 4000));
    predefinedPriceFilters.add(new FilterPriceEntryDTO(4000, 6000));
    predefinedPriceFilters.add(new FilterPriceEntryDTO(6000, 8000));
    predefinedPriceFilters.add(new FilterPriceEntryDTO(8000, null));
  }

  @PermitAll
  public SearchResultDTO search(SightEventPagedCollectionConfig seConfig, Integer minPrice,
      Integer maxPrice) {
    seConfig.onlyAvailable();
    seConfig.onlyActive();
    seConfig.onlyPublished();
    seConfig.setOrderColumn("random()");
    seConfig.setFetchCategories(true);
    seConfig.setFetchTags(true);
    PagedEntityCollection<SightEvent> bos = seService.getList(seConfig);
    List<SightEvent> ses = bos.items.stream()
        .filter(SightEvent::isAccessible)
        .collect(Collectors.toList());
    List<SightEventDTO> sightEventDtos = ses.stream()
        .map(DtoMapper::getDTO)
        .collect(toList());
    seService.fetchTicketPoolDefinitions(ses, sightEventDtos, false, true);
    sightEventDtos = filterAvailableOnPortal(ses, sightEventDtos, seConfig.getDateFrom(), seConfig.getDateTo());
    Map<Long, SightEventDTO> sightEventDtosById = sightEventDtos.stream()
        .collect(toMap(dto -> dto.id, dto -> dto));
    ses = ses.stream()
        .filter(sightEvent -> sightEventDtosById.containsKey(sightEvent.getId()))
        .collect(toList());

    if (minPrice != null) {
      ses = ses.stream()
          .filter(se -> {
            SightEventDTO dto = sightEventDtosById.get(se.getId());
            return dto != null && dto.minPrice != null && dto.minPrice >= minPrice;
          })
          .collect(toList());
    }
    if (maxPrice != null) {
      ses = ses.stream()
          .filter(se -> {
            SightEventDTO dto = sightEventDtosById.get(se.getId());
            return dto != null && dto.minPrice != null && dto.minPrice <= maxPrice;
          })
          .collect(toList());
    }

    Map<Sight, List<SightEvent>> ss =
        ses.stream().collect(groupingBy(SightEvent::getSight));

    List<Long> favouriteSights = List.of();
    User loggedUser = userService.getLoggedUser();
    if (loggedUser != null) {
      favouriteSights = sightService.getAllFavouritesIdsForLoggedUser(loggedUser);
    }
    LanguageVersion languageVersion = seConfig.getLanguage();
    List<Tag> resultTags = tService.translateEntities(getTags(ses), languageVersion);
    tagService.markPromotionalForActiveCampaigns(resultTags);
    SearchResultDTO oro = new SearchResultDTO();
    List<Long> finalFavouriteSights = favouriteSights;
    oro.sights = ss.entrySet().stream().map(entry -> {
      Sight s = tService.translateEntity(entry.getKey(), languageVersion);
      List<SightEvent> se = entry.getValue();
      List<Category> categories = getCategories(se);
      List<Tag> translatedTags = getTags(se);

      SightDTO dto = DtoMapper.getDTO(s);
      dto.favourite = finalFavouriteSights.contains(s.getId());
      dto.sightEvents = se.stream()
          .map(sightEvent -> {
            SightEventDTO sightEventDto = sightEventDtosById.get(sightEvent.getId());
            if (sightEventDto != null && sightEvent.getTags() != null) {
              sightEventDto.tags = sightEvent.getTags().stream()
                  .map(SightEventTag::getTag)
                  .map(DtoMapper::getDTO)
                  .collect(toSet());
            }
            return sightEventDto;
          })
          .filter(Objects::nonNull)
          .collect(toList());
      findCheapestPricedSightEvent(dto.sightEvents).ifPresent(cheapest -> {
        dto.minPrice = cheapest.minPrice;
        dto.minDiscountPrice = cheapest.minDiscountPrice;
      });
      dto.categories = tService.translateEntities(categories, languageVersion).stream()
          .map(DtoMapper::getDTO)
          .collect(toSet());
      dto.tags = translatedTags.stream()
          .map(DtoMapper::getDTO)
          .collect(toSet());
      return dto;
    }).collect(toList());
    return oro;
  }

  Optional<SightEventDTO> findCheapestPricedSightEvent(List<SightEventDTO> sightEvents) {
    if (sightEvents == null) {
      return Optional.empty();
    }
    return sightEvents.stream()
        .filter(sightEvent -> sightEvent.minPrice != null)
        .min(Comparator.comparing(sightEvent -> sightEvent.minPrice));
  }

  List<SightEventDTO> filterAvailableOnPortal(Collection<SightEvent> offers,
      List<SightEventDTO> sightEvents, Date from, Date to) {
    return seService.filterAvailableOnPortal(offers, sightEvents, from, to);
  }

  private List<Tag> getTags(List<SightEvent> ses) {
    return ses.stream()
        .filter(event -> event.getTags() != null)
        .flatMap(event -> event.getTags().stream())
        .map(SightEventTag::getTag)
        .distinct()
        .collect(toList());
  }

  private List<Category> getCategories(List<SightEvent> ses) {
    return ses.stream()
        .filter(event -> event.getCategories() != null)
        .flatMap(event -> event.getCategories().stream())
        .map(SightEventCategory::getCategory)
        .distinct()
        .collect(toList());
  }

  @PermitAll
  public FilterDTO filters(LanguageVersion languageVersion) {
    return filters(languageVersion, null);
  }

  @PermitAll
  public FilterDTO filters(LanguageVersion languageVersion, String voivodeship) {
    FilterDTO filter = new FilterDTO();
    filter.prices = predefinedPriceFilters;
    filter.city = seService.getCitiesForPublicEvents(voivodeship);
    filter.voivodeship = seService.getVoivodeshipsForPublicEvents();
    Collection<Category> categories =
        catService.pagedList(new CategoryPagedCollectionConfig()).items;
    categories = tService.translateEntities(categories, languageVersion);
    filter.categories = categories.stream().map(DtoMapper::getDTO).collect(toList());
    Collection<Tag> tags = tagService.pagedList(new TagPagedCollectionConfig()).items;
    tags = tService.translateEntities(tags, languageVersion);
    tagService.markPromotionalForActiveCampaigns(tags);
    filter.tags = sortTagsAlphabetically(
        tags.stream().map(DtoMapper::getDTO).collect(toList()), languageVersion);
    return filter;
  }

  List<TagDTO> sortTagsAlphabetically(Collection<TagDTO> tags,
      LanguageVersion languageVersion) {
    Collator collator = Collator.getInstance(Locale.forLanguageTag(languageVersion.getLanuage()));
    collator.setStrength(Collator.SECONDARY);
    Comparator<String> labelComparator = collator::compare;

    return tags.stream()
        .sorted(Comparator.comparing(tag -> tag.label,
            Comparator.nullsLast(labelComparator)))
        .collect(toList());
  }

}
