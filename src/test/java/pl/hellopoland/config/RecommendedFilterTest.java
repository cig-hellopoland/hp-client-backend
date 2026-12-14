package pl.hellopoland.config;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class RecommendedFilterTest {
  private List<Entry> filters(Long... ids) {
    var config = new SightEventPagedCollectionConfig();
    config.setCategoriesIdsArray(ids);
    return config.getConditions() == null ? List.of() : new ArrayList<>(config.getConditions());
  }

  @Test public void recommendationAndTopicMustMatchTheSameOffer() {
    var parts = filters(15L, 10L, 3L, 10L);
    assertEquals(2, parts.size());
    assertEquals(10L, parts.get(0).value);
    assertEquals(List.of(15L, 3L), parts.get(1).value);
    for (Entry entry : parts) {
      assertTrue(entry.toString().startsWith("e.id in (select sightEvent.id "));
      assertTrue(entry.toString().contains(":" + entry.parameterName));
    }
  }

  @Test public void recommendationAloneDoesNotCreateAnEmptyInClause() {
    assertEquals(1, filters(10L).size());
    assertEquals(10L, filters(10L).get(0).value);
  }

  @Test public void topicsAreCombinedIntoOneInClause() {
    assertTrue(filters().isEmpty());
    assertEquals(1, filters(7L,12L).size());
    assertEquals(List.of(7L,12L), filters(7L,12L).get(0).value);
  }
}
