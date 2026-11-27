package edu.sjsu.inclusiveci;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

/** M1: static Spring Modulith verification (no Spring context, no database). Req 1.2. */
class ModularityTest {

  private static final ApplicationModules MODULES = ApplicationModules.of(InclusiveCiApplication.class);

  @Test
  void modulesHaveNoCyclesAndNoInternalAccess() {
    MODULES.verify();
  }

  @Test
  void findingEvaluationIsAModule() {
    assertTrue(MODULES.getModuleByName("findingevaluation").isPresent(), MODULES.toString());
  }

  /** Allowed dependencies are declared in each module's package-info and enforced by verify(). */
  @Test
  void scanOrchestrationAndGitHubIntegrationAreModules() {
    assertTrue(MODULES.getModuleByName("scanorchestration").isPresent(), MODULES.toString());
    assertTrue(MODULES.getModuleByName("githubintegration").isPresent(), MODULES.toString());
  }
}
