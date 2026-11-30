package pl.hellopoland.externaltickets;

import org.junit.Test;
import pl.hellopoland.exception.conflict.ConflictingException;
import static org.junit.Assert.*;

public class ExternalCatalogContentTest {
  @Test public void blankDescriptionsRemainMissingInsteadOfInventingContent() {
    assertNull(ExternalCatalogContent.description(null));
    assertNull(ExternalCatalogContent.description(" \n "));
  }
  @Test public void supplierTextCannotInjectHtmlIntoThePublicTemplates() {
    assertEquals("Zwiedzanie &amp; warsztaty<br>&lt;script&gt;alert(1)&lt;/script&gt;",
        ExternalCatalogContent.description(" Zwiedzanie & warsztaty\r\n<script>alert(1)</script> "));
  }
  @Test public void longDescriptionsAreRejectedWithoutSilentTruncation() {
    assertEquals(2500, ExternalCatalogContent.description("a".repeat(2500)).length());
    try { ExternalCatalogContent.description("a".repeat(2501)); fail("Must fit the HP column"); }
    catch (ConflictingException expected) { assertTrue(expected.getMessage().contains("2500")); }
    try { ExternalCatalogContent.description("&".repeat(501)); fail("Escaped content must also fit"); }
    catch (ConflictingException expected) { /* expected */ }
  }
}
