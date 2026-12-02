package edu.sjsu.inclusiveci.githubintegration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Logs once at startup whether the check publisher is enabled, naming settings but never their values. */
@Component
class PublisherStartupLog implements ApplicationListener<ApplicationReadyEvent> {

  private static final Logger log = LoggerFactory.getLogger(PublisherStartupLog.class);

  private final Environment env;

  PublisherStartupLog(Environment env) {
    this.env = env;
  }

  @Override
  public void onApplicationEvent(ApplicationReadyEvent event) {
    if (CheckPublisherConfiguration.settingsPresent(env)) {
      log.info("GitHub check publisher enabled");
    } else {
      log.info("GitHub check publisher disabled: INCLUSIVECI_GITHUB_APP_ID and "
          + "INCLUSIVECI_GITHUB_PRIVATE_KEY_PATH are not both set");
    }
  }
}
