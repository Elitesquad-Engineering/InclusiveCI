package edu.sjsu.inclusiveci.githubintegration;
import static org.assertj.core.api.Assertions.assertThat;
import edu.sjsu.inclusiveci.DatabaseSpringTest;
import edu.sjsu.inclusiveci.DatabaseTestSupport;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
/**
 * Wiring of the real client (Req 6.1, 6.4): with both GitHub App settings (a temporary PEM file of
 * a generated key and a loopback stub URL) the full application context creates {@link
 * GitHubAppClient} and the publisher that uses it. The scheduler's first run is an hour away and
 * nothing calls the stub URL. An unusable key stops startup with a message that names only the
 * setting and the file's state.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class GitHubAppClientConfigurationTest extends DatabaseSpringTest {
  private static final Path KEY_DIR = createTempDir();
  private static final Path KEY_FILE = GitHubTestKeys.writePem(KEY_DIR, GitHubTestKeys.pkcs8Pem(GitHubTestKeys.RSA_2048));
  @Autowired ApplicationContext application;
  private static Path createTempDir() {
    try {
      return Files.createTempDirectory("inclusiveci-github-test");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
  @DynamicPropertySource
  static void gitHubSettings(DynamicPropertyRegistry registry) {
    registry.add("inclusiveci.github.app-id", () -> "4242");
    registry.add("inclusiveci.github.private-key-path", KEY_FILE::toString);
    registry.add("inclusiveci.github.api-url", () -> "http://127.0.0.1:9");
    registry.add("inclusiveci.github.publisher.initial-delay-ms", () -> "3600000");
  }
  @AfterAll
  static void deleteKey() throws IOException {
    Files.deleteIfExists(KEY_FILE);
    Files.deleteIfExists(KEY_DIR);
  }
  @Test
  void bothSettingsCreateTheAppClientAndThePublisher() {
    GitHubClient client = application.getBean(GitHubClient.class);
    assertThat(client).isInstanceOf(GitHubAppClient.class);
    assertThat(client.toString()).isEqualTo("GitHubAppClient[apiBase=http://127.0.0.1:9, appId=4242]");
    assertThat(application.getBeansOfType(GitHubClient.class)).hasSize(1);
    assertThat(application.getBean(CheckPublisher.class)).isNotNull();
    assertThat(application.getBean(CheckPublisherConfiguration.ScheduledCheckPublisher.class)).isNotNull();
  }
  @Test
  void unusableKeyFileStopsStartupWithoutPathOrContents() throws IOException {
    DataSource ds = DatabaseTestSupport.newAppDataSource(); // opens connections only on use; none here
    ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(CheckPublisherConfiguration.class, GitHubAppClientConfiguration.class)
        .withBean(JdbcClient.class, () -> JdbcClient.create(ds))
        .withBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(ds))
        .withPropertyValues("inclusiveci.github.app-id=4242", "inclusiveci.github.publisher.initial-delay-ms=3600000");
    runner.run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(GitHubAppClient.class));
    Path missing = KEY_DIR.resolve("missing-key.pem");
    runner.withPropertyValues("inclusiveci.github.private-key-path=" + missing).run(ctx -> {
      assertThat(ctx).hasFailed();
      assertThat(rootMessage(ctx.getStartupFailure())).contains("does not exist").doesNotContain("missing-key");
    });
    Path garbage = Files.writeString(KEY_DIR.resolve("garbage-key.pem"), "secret-looking-garbage-content");
    try {
      runner.withPropertyValues("inclusiveci.github.private-key-path=" + garbage).run(ctx -> {
        assertThat(ctx).hasFailed();
        assertThat(rootMessage(ctx.getStartupFailure()))
            .contains("exists but is not a PKCS#8 PEM private key")
            .doesNotContain("secret-looking-garbage-content")
            .doesNotContain("garbage-key");
      });
    } finally {
      Files.deleteIfExists(garbage);
    }
    runner.withPropertyValues("inclusiveci.github.private-key-path=" + KEY_FILE).run(ctx -> {
      assertThat(ctx).hasNotFailed().hasSingleBean(GitHubAppClient.class).hasSingleBean(CheckPublisher.class);
      assertThat(ctx.getBean(GitHubClient.class).toString()).contains("apiBase=https://api.github.com");
    });
  }
  private static String rootMessage(Throwable t) {
    Throwable root = t;
    while (root.getCause() != null) root = root.getCause();
    return root.getMessage();
  }
}
