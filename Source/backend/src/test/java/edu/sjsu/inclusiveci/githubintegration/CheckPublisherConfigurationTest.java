package edu.sjsu.inclusiveci.githubintegration;

import static org.assertj.core.api.Assertions.assertThat;

import edu.sjsu.inclusiveci.DatabaseSpringTest;
import edu.sjsu.inclusiveci.DatabaseTestSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The scheduled publisher exists only when both GitHub App settings are set (Req 6.4); the full
 * application context of the database tests, which has none, starts without it.
 */
class CheckPublisherConfigurationTest extends DatabaseSpringTest {

  @Autowired ApplicationContext application;

  @Test
  void applicationStartsWithoutPublisherWhenGitHubSettingsAreAbsent() {
    assertThat(application.getBeanProvider(CheckPublisher.class).getIfAvailable()).isNull();
    assertThat(application.getBeanProvider(CheckPublisherConfiguration.ScheduledCheckPublisher.class).getIfAvailable())
        .isNull();
    assertThat(application.getBean(CheckPublicationQueue.class)).isNotNull();
  }

  @Test
  void publisherIsScheduledOnlyWithBothSettings() {
    DataSource ds = DatabaseTestSupport.newAppDataSource(); // opens connections only on use; none here
    ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(CheckPublisherConfiguration.class)
        .withBean(JdbcClient.class, () -> JdbcClient.create(ds))
        .withBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(ds))
        .withBean(GitHubClient.class, FakeGitHubClient::new)
        .withBean(Clock.class, () -> Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))
        .withPropertyValues("inclusiveci.github.publisher.initial-delay-ms=3600000");

    runner.run(ctx -> assertThat(ctx).doesNotHaveBean(CheckPublisher.class));
    runner.withPropertyValues("inclusiveci.github.app-id=12345")
        .run(ctx -> assertThat(ctx).doesNotHaveBean(CheckPublisher.class));
    runner.withPropertyValues("inclusiveci.github.app-id=12345", "inclusiveci.github.private-key-path=  ")
        .run(ctx -> assertThat(ctx).doesNotHaveBean(CheckPublisher.class));
    runner.withPropertyValues("inclusiveci.github.app-id=12345", "inclusiveci.github.private-key-path=/nonexistent/key.pem")
        .run(ctx -> {
          assertThat(ctx).hasNotFailed();
          assertThat(ctx).hasSingleBean(CheckPublisher.class);
          assertThat(ctx).hasSingleBean(CheckPublisherConfiguration.ScheduledCheckPublisher.class);
        });
  }
}
