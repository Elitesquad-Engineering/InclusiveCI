package edu.sjsu.inclusiveci.githubintegration;
import java.net.URI;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
/**
 * The real {@link GitHubClient} for the publisher (Req 6.1, 6.4), active under the same condition
 * as {@link CheckPublisherConfiguration}: both {@code inclusiveci.github.app-id} and {@code
 * inclusiveci.github.private-key-path} are non-blank. The private key is read when the bean is
 * created, so an unusable key stops startup with a message that says only whether the file exists
 * and why it was rejected. {@code inclusiveci.github.api-url} defaults to {@value
 * GitHubAppClient#DEFAULT_API_URL}.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(CheckPublisherConfiguration.GitHubSettingsPresent.class)
class GitHubAppClientConfiguration {
  static final String API_URL = "inclusiveci.github.api-url";
  @Bean
  GitHubAppClient gitHubAppClient(Environment env, ObjectProvider<Clock> clock) {
    GitHubAppJwt jwt = GitHubAppJwt.load(
        env.getRequiredProperty(CheckPublisherConfiguration.APP_ID).trim(),
        env.getRequiredProperty(CheckPublisherConfiguration.PRIVATE_KEY_PATH));
    String apiUrl = env.getProperty(API_URL, "");
    URI base = URI.create(GitHubAppClient.apiBase(apiUrl.isBlank() ? GitHubAppClient.DEFAULT_API_URL : apiUrl));
    return GitHubAppClient.create(jwt, base, clock.getIfAvailable(Clock::systemUTC));
  }
}
