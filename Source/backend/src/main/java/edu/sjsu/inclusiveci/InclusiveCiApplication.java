package edu.sjsu.inclusiveci;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * InclusiveCI backend. Application modules are the top-level packages below this one:
 * {@code findingevaluation}, {@code scanorchestration} and {@code githubintegration}.
 */
@SpringBootApplication
public class InclusiveCiApplication {

  public static void main(String[] args) {
    SpringApplication.run(InclusiveCiApplication.class, args);
  }
}
