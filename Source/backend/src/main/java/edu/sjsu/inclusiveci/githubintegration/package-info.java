/**
 * GitHub Integration: the {@code check_publication} outbox and its publisher. The public types
 * {@link edu.sjsu.inclusiveci.githubintegration.CheckPublicationQueue} and {@link
 * edu.sjsu.inclusiveci.githubintegration.PublishCheckCommand} are the only API; the publisher,
 * the GitHub client interface and its outcomes are package-private, and sub-packages are internal.
 * Depends on no other application module.
 */
@ApplicationModule(allowedDependencies = {})
package edu.sjsu.inclusiveci.githubintegration;

import org.springframework.modulith.ApplicationModule;
