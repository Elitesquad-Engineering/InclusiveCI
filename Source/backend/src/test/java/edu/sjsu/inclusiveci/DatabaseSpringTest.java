package edu.sjsu.inclusiveci;

import org.junit.jupiter.api.BeforeAll;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base for Spring Boot tests against the real PostgreSQL test database (Req 7.1).
 *
 * <p>The datasource URL is replaced by {@link DatabaseTestSupport#testJdbcUrl()}, so the
 * application (app role) and its Flyway (migrator role) only ever reach {@code
 * INCLUSIVECI_DB_TEST_NAME}. Missing settings or an unreachable database make the context fail to
 * start, so these tests fail rather than skip. Every subclass shares one cached context; the schema
 * is cleaned and migrated once per test class, and tests isolate themselves with random keys.
 */
@SpringBootTest(
    classes = InclusiveCiApplication.class,
    properties = {
      "inclusiveci.operator-token=" + DatabaseSpringTest.TEST_OPERATOR_TOKEN,
      // Never publish from shared test contexts, even if GitHub settings exist in the environment.
      "inclusiveci.github.app-id=",
      "inclusiveci.github.private-key-path=",
      // The app role allows 20 connections. Cached test contexts and the restart test's contexts
      // share that limit, so each pool grows only on demand and stays small.
      "spring.datasource.hikari.maximum-pool-size=8",
      "spring.datasource.hikari.minimum-idle=1"
    })
public abstract class DatabaseSpringTest {

  /** Dummy operator token for tests only (at least 32 characters); not a real credential. */
  public static final String TEST_OPERATOR_TOKEN = "test-only-operator-token-not-a-secret-0001";

  @DynamicPropertySource
  static void testDatabase(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", DatabaseTestSupport::testJdbcUrl);
    registry.add("inclusiveci.contracts-dir", () -> System.getProperty("inclusiveci.contractsDir"));
  }

  @BeforeAll
  static void cleanAndMigrateTestDatabase() {
    DatabaseTestSupport.cleanAndMigrate();
  }
}
