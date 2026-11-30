package pl.hellopoland.biledo;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import pl.hellopoland.service.ServiceSuperclass;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class BiledoConfigurationTest {
  private final Map<String, String> saved = new HashMap<>();
  private static final String[] KEYS = {
      "biledo.environment", "biledo.clientUuid", "biledo.clientKey", "biledo.enableSandboxCheckout"
  };

  @Before public void configure() {
    // Force the shared runtime loader before setting test-only properties.
    ServiceSuperclass.configurationProperty("biledo.environment");
    for (String name : KEYS) saved.put(name, System.getProperty(name));
    System.setProperty(KEYS[0], "sandbox");
    System.setProperty(KEYS[1], "00000000-0000-0000-0000-000000000001");
    System.setProperty(KEYS[2], "fixture-only");
    System.setProperty(KEYS[3], "true");
  }

  @After public void restore() {
    saved.forEach((name, value) -> {
      if (value == null) System.clearProperty(name); else System.setProperty(name, value);
    });
  }

  @Test public void propertiesTakePrecedenceAndLegacyEnvironmentStillWorks() {
    var properties = Map.of("property", " sandbox ");
    var environment = Map.of("ENV", "production");
    assertEquals("sandbox", BiledoConfiguration.resolve("property", "ENV", properties::get, environment::get));
    assertEquals("production", BiledoConfiguration.resolve("missing", "ENV", properties::get, environment::get));
    assertNull(BiledoConfiguration.resolve("missing", "NONE", properties::get, environment::get));
    assertEquals("", BiledoConfiguration.resolve("property", "ENV", key -> " ", environment::get));
  }

  @Test public void catalogAndCheckoutUseTheSameRuntimeProperties() {
    var client = new BiledoCatalogClient();
    var adapter = new BiledoTicketAdapter();
    adapter.client = client;
    assertEquals("sandbox", client.environment());
    assertTrue(client.configuredFor("sandbox"));
    assertTrue(adapter.canRead("sandbox"));
    assertTrue(adapter.canSell("sandbox"));
    assertFalse(client.configuredFor("production"));
    assertFalse(client.configuredFor(null));
    System.setProperty("biledo.enableSandboxCheckout", "false");
    assertFalse(adapter.canSell("sandbox"));
    System.setProperty("biledo.enableSandboxCheckout", "");
    assertFalse(adapter.canSell("sandbox"));
  }

  @Test public void productionCanBeReadButCannotSellWithTheSandboxSwitch() {
    System.setProperty("biledo.environment", "production");
    var client = new BiledoCatalogClient();
    var adapter = new BiledoTicketAdapter();
    adapter.client = client;
    assertEquals("production", client.environment());
    assertTrue(adapter.canRead("production"));
    assertFalse(adapter.canSell("production"));
    assertFalse(adapter.canSell("sandbox"));
  }

  @Test public void missingCredentialsAndInvalidEnvironmentStayUnavailable() {
    var client = new BiledoCatalogClient();
    System.setProperty("biledo.clientKey", " ");
    assertFalse(client.configuredFor("sandbox"));
    expectUnavailable(client);
    System.setProperty("biledo.clientKey", "fixture-only");
    System.setProperty("biledo.environment", "invalid");
    assertFalse(client.configuredFor("sandbox"));
    expectUnavailable(client);
  }

  @Test public void credentialsAreRedactedByTheExistingRuntimeLogger() throws Exception {
    var formatter = ServiceSuperclass.class.getDeclaredMethod("propertyForLog", Map.Entry.class);
    formatter.setAccessible(true);
    for (String key : new String[]{"biledo.clientKey", "biledo.clientUuid", "BILEDO.CLIENTKEY"}) {
      String result = (String) formatter.invoke(null, Map.entry(key, "fixture-only"));
      assertFalse(result.contains("fixture-only"));
      assertTrue(result.contains("[REDACTED]"));
    }
    assertEquals("biledo.environment=sandbox",
        formatter.invoke(null, Map.entry("biledo.environment", "sandbox")));
  }

  @Test public void localPropertiesAreLoadedBeforeTheFirstBiledoClientCall() throws Exception {
    Path file = Files.createTempFile("biledo-runtime-fixture-", ".properties");
    try {
      Files.writeString(file, """
          biledo.environment=sandbox
          biledo.clientUuid=00000000-0000-0000-0000-000000000001
          biledo.clientKey=fixture-only
          biledo.enableSandboxCheckout=true
          """, StandardCharsets.UTF_8);
      String binary = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
      String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
      var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", binary).toString(),
          "-Dlocal.runtime.properties=" + file, "-cp", classpath, StartupProbe.class.getName())
          .redirectErrorStream(true).start();
      if (!child.waitFor(30, TimeUnit.SECONDS)) {
        child.destroyForcibly();
        fail("Runtime configuration startup probe timed out");
      }
      assertEquals("Runtime configuration startup probe failed", 0, child.exitValue());
      assertTrue(new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8)
          .contains("Biledo local runtime configuration OK"));
    } finally {
      Files.deleteIfExists(file);
    }
  }

  private static void expectUnavailable(BiledoCatalogClient client) {
    try { client.environment(); fail("Expected configuration failure"); }
    catch (BiledoCatalogClient.CatalogUnavailable failure) {
      assertEquals(503, failure.status());
      assertFalse(failure.getMessage().contains("fixture-only"));
    }
  }

  public static class StartupProbe {
    public static void main(String[] args) {
      // Biledo is deliberately the first code that accesses the runtime loader in this JVM.
      var client = new BiledoCatalogClient();
      if (!"sandbox".equals(client.environment()) || !client.configuredFor("sandbox")) {
        throw new AssertionError("Local runtime catalog settings were not loaded");
      }
      if (!"fixture-only".equals(BiledoConfiguration.value("biledo.clientKey", "BILEDO_CLIENT_KEY"))) {
        throw new AssertionError("Local runtime credential was not loaded");
      }
      var adapter = new BiledoTicketAdapter();
      adapter.client = client;
      if (!adapter.canSell("sandbox")) throw new AssertionError("Local runtime checkout flag was not loaded");
      System.out.println("Biledo local runtime configuration OK");
    }
  }
}
