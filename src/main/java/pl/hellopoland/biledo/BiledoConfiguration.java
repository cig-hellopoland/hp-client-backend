package pl.hellopoland.biledo;

import java.util.function.Function;
import pl.hellopoland.service.ServiceSuperclass;

/** Uses the same local.runtime.properties override as the rest of the backend. */
final class BiledoConfiguration {
  private BiledoConfiguration() {}

  static String value(String property, String environmentVariable) {
    return resolve(property, environmentVariable, ServiceSuperclass::configurationProperty, System::getenv);
  }

  static String resolve(String property, String environmentVariable,
                        Function<String, String> properties, Function<String, String> environment) {
    String value = properties.apply(property);
    // An explicitly empty property disables the setting rather than restoring an old environment value.
    if (value == null) value = environment.apply(environmentVariable);
    return value == null ? null : value.strip();
  }

  static boolean sandboxCheckoutEnabled() {
    return "true".equalsIgnoreCase(value("biledo.enableSandboxCheckout", "BILEDO_ENABLE_SANDBOX_CHECKOUT"));
  }
}
