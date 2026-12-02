package edu.sjsu.inclusiveci.githubintegration;

import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The scheduled publisher (Req 5.2, 6.4). Active only when the GitHub App settings {@code
 * inclusiveci.github.app-id} and {@code inclusiveci.github.private-key-path} are both set; without
 * them no publisher bean and no scheduling exist and the application still starts. When active it
 * requires a {@link GitHubClient} bean, which {@link GitHubAppClientConfiguration} provides under
 * the same condition. The {@link Clock} is injectable and defaults to UTC system
 * time.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Conditional(CheckPublisherConfiguration.GitHubSettingsPresent.class)
class CheckPublisherConfiguration {

  static final String APP_ID = "inclusiveci.github.app-id";
  static final String PRIVATE_KEY_PATH = "inclusiveci.github.private-key-path";

  /** Whether both GitHub App settings are non-blank. Only presence is checked; values are never logged. */
  static boolean settingsPresent(Environment env) {
    return hasText(env.getProperty(APP_ID)) && hasText(env.getProperty(PRIVATE_KEY_PATH));
  }

  private static boolean hasText(String s) {
    return s != null && !s.isBlank();
  }

  static final class GitHubSettingsPresent implements Condition {
    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
      return settingsPresent(context.getEnvironment());
    }
  }

  @Bean
  CheckPublisher checkPublisher(JdbcClient jdbc, PlatformTransactionManager transactionManager, GitHubClient github) {
    return new CheckPublisher(jdbc, transactionManager, github);
  }

  @Bean
  ScheduledCheckPublisher scheduledCheckPublisher(CheckPublisher publisher, ObjectProvider<Clock> clock) {
    return new ScheduledCheckPublisher(publisher, clock.getIfAvailable(Clock::systemUTC));
  }

  /** Calls {@link CheckPublisher#runOnce} with the clock's time at a fixed delay. */
  static final class ScheduledCheckPublisher {
    private static final Logger log = LoggerFactory.getLogger(ScheduledCheckPublisher.class);

    private final CheckPublisher publisher;
    private final Clock clock;

    ScheduledCheckPublisher(CheckPublisher publisher, Clock clock) {
      this.publisher = publisher;
      this.clock = clock;
    }

    @Scheduled(
        initialDelayString = "${inclusiveci.github.publisher.initial-delay-ms:15000}",
        fixedDelayString = "${inclusiveci.github.publisher.delay-ms:15000}")
    void publishDue() {
      try {
        publisher.runOnce(clock.instant());
      } catch (RuntimeException e) {
        // e.g. the database is briefly unavailable; leases make the next run safe. Type only.
        log.warn("check publisher run failed with {}", e.getClass().getName());
      }
    }
  }
}
