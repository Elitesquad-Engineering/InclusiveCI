package edu.sjsu.inclusiveci;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;

/**
 * Makes {@link DbSettings} visible to Spring, so the {@code ${INCLUSIVECI_DB_*}} placeholders in
 * {@code application.yaml} resolve from either the real environment or the local env file. The
 * property source is placed directly after the system environment, so system properties and real
 * environment variables keep precedence. The application datasource uses the app role and Flyway
 * the migrator role, exactly as configured in {@code application.yaml}.
 */
public class DbSettingsEnvironmentPostProcessor implements EnvironmentPostProcessor {
  static final String SOURCE_NAME = "inclusiveciDbSettings";

  @Override
  public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
    apply(environment, DbSettings.load());
  }

  static void apply(ConfigurableEnvironment environment, DbSettings settings) {
    Map<String, Object> props = new LinkedHashMap<>(settings.asMap());
    if (props.isEmpty()) return;
    MapPropertySource source = new MapPropertySource(SOURCE_NAME, props);
    MutablePropertySources sources = environment.getPropertySources();
    String env = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
    if (sources.contains(env)) {
      sources.addAfter(env, source);
    } else {
      sources.addLast(source);
    }
  }
}
