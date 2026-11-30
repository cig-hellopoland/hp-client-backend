package pl.hellopoland.biledo;

import jakarta.json.Json;
import jakarta.json.JsonValue;
import org.junit.Test;
import java.util.UUID;
import static org.junit.Assert.*;

public class BiledoCatalogDescriptionTest {
  @Test public void readsOptionalEventDescriptionOnlyForTheExpectedPartnerAndEvent() {
    UUID partner = UUID.randomUUID(), event = UUID.randomUUID();
    var source = Json.createObjectBuilder().add("uuid", event.toString()).add("partner_uuid", partner.toString()).add("desc", "Opis wystawy").build();
    var client = client(source);
    assertEquals("Opis wystawy", client.eventDescription(partner, event));
    try { client.eventDescription(UUID.randomUUID(), event); fail("Wrong partner"); }
    catch (BiledoCatalogClient.CatalogUnavailable expected) { assertEquals(409, expected.status()); }
    try { client.eventDescription(partner, UUID.randomUUID()); fail("Wrong event"); }
    catch (BiledoCatalogClient.CatalogUnavailable expected) { assertEquals(409, expected.status()); }
  }
  @Test public void missingDescriptionDoesNotBlockAnOtherwiseValidEvent() {
    UUID partner = UUID.randomUUID(), event = UUID.randomUUID();
    assertNull(client(Json.createObjectBuilder().add("uuid", event.toString()).add("partner_uuid", partner.toString()).build())
        .eventDescription(partner, event));
  }
  private BiledoCatalogClient client(JsonValue value) {
    return new BiledoCatalogClient() { @Override JsonValue read(String path) { return value; } };
  }
}
