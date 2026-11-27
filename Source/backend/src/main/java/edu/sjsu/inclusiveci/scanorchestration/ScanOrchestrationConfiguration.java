package edu.sjsu.inclusiveci.scanorchestration;

import edu.sjsu.inclusiveci.findingevaluation.FindingEvaluation;
import edu.sjsu.inclusiveci.findingevaluation.TrustedContracts;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Beans that wrap the Spring-free Finding Evaluation API. */
@Configuration(proxyBeanMethods = false)
class ScanOrchestrationConfiguration {

  /** Trusted manifest and schemas, loaded and validated once at startup from {@code inclusiveci.contracts-dir}. */
  @Bean
  TrustedContracts trustedContracts(@Value("${inclusiveci.contracts-dir}") String contractsDir) {
    return TrustedContracts.load(Path.of(contractsDir).toAbsolutePath().normalize());
  }

  /** The unchanged comparator and policy evaluator behind the Finding Evaluation facade. */
  @Bean
  EvidenceEvaluator evidenceEvaluator(TrustedContracts contracts) {
    return new FindingEvaluation(contracts)::evaluate;
  }
}
