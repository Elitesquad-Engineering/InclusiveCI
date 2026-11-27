/**
 * Scan Orchestration: trusted run registration, evidence ingestion and evaluation. It
 * exposes no Java API, only HTTP endpoints, and may use only the base-package APIs of Finding
 * Evaluation and GitHub Integration.
 */
@ApplicationModule(allowedDependencies = {"findingevaluation", "githubintegration"})
package edu.sjsu.inclusiveci.scanorchestration;

import org.springframework.modulith.ApplicationModule;
