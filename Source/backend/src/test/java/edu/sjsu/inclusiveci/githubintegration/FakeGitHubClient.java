package edu.sjsu.inclusiveci.githubintegration;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

/**
 * Deterministic in-memory stand-in for GitHub's check runs API (no network). It keeps the check
 * runs it "created" and, like GitHub, does not enforce uniqueness of {@code external_id}: two
 * creates make two check runs. Every call is recorded. Each method answers from its script (one
 * scripted behavior per call, in order) and otherwise behaves like a healthy GitHub.
 */
final class FakeGitHubClient implements GitHubClient {

  /** One recorded call: {@code CREATE}, {@code UPDATE} or {@code LIST}. */
  record Call(String action, Long checkRunId, CheckRunPayload payload) {}

  /** A check run as stored on the fake GitHub side. */
  record StoredRun(long id, CheckRunPayload payload) {}

  /** A scripted answer to one call. */
  @FunctionalInterface
  interface Behavior {
    GitHubOutcome answer(FakeGitHubClient github, Call call);
  }

  /** Thrown by a scripted call to simulate the publisher's process dying mid-call. */
  static final class SimulatedCrash extends Error {
    SimulatedCrash() {
      super("simulated crash", null, false, false);
    }
  }

  private final Deque<Behavior> createScript = new ArrayDeque<>();
  private final Deque<Behavior> updateScript = new ArrayDeque<>();
  private final Deque<Behavior> listScript = new ArrayDeque<>();
  private final List<Call> calls = new ArrayList<>();
  private final List<StoredRun> runs = new ArrayList<>();
  private long nextId = 9_000_001L;
  private volatile Duration latency = Duration.ZERO;

  // ---- scripting

  synchronized FakeGitHubClient onCreate(Behavior... behaviors) {
    createScript.addAll(List.of(behaviors));
    return this;
  }

  synchronized FakeGitHubClient onUpdate(Behavior... behaviors) {
    updateScript.addAll(List.of(behaviors));
    return this;
  }

  synchronized FakeGitHubClient onList(Behavior... behaviors) {
    listScript.addAll(List.of(behaviors));
    return this;
  }

  /** Adds a delay to every call, outside the fake's lock (concurrency tests). */
  FakeGitHubClient latency(Duration latency) {
    this.latency = latency;
    return this;
  }

  /** Answers {@code outcome} without any effect on the fake GitHub side. */
  static Behavior respond(GitHubOutcome outcome) {
    return (github, call) -> outcome;
  }

  /** Creates the check run, then answers {@code outcome} (the response was lost). */
  static Behavior createThenRespond(GitHubOutcome outcome) {
    return (github, call) -> {
      github.store(call.payload());
      return outcome;
    };
  }

  /** Creates the check run, then the caller dies before seeing the response. */
  static Behavior createThenCrash() {
    return (github, call) -> {
      github.store(call.payload());
      throw new SimulatedCrash();
    };
  }

  /** The caller dies before the request is sent. */
  static Behavior crashBeforeSend() {
    return (github, call) -> {
      throw new SimulatedCrash();
    };
  }

  /** Runs {@code sideEffect} (e.g. a concurrent database change), then behaves normally. */
  static Behavior after(Runnable sideEffect) {
    return (github, call) -> {
      sideEffect.run();
      return github.healthy(call);
    };
  }

  // ---- GitHubClient

  @Override
  public GitHubOutcome create(CheckRunPayload payload) {
    return handle(new Call("CREATE", null, payload), createScript);
  }

  @Override
  public GitHubOutcome update(long checkRunId, CheckRunPayload payload) {
    return handle(new Call("UPDATE", checkRunId, payload), updateScript);
  }

  @Override
  public GitHubOutcome findByExternalId(CheckRunPayload payload) {
    return handle(new Call("LIST", null, payload), listScript);
  }

  private GitHubOutcome handle(Call call, Deque<Behavior> script) {
    sleep();
    Behavior behavior;
    synchronized (this) {
      calls.add(call);
      behavior = script.pollFirst();
    }
    return behavior == null ? healthy(call) : behavior.answer(this, call);
  }

  /** What a healthy GitHub answers. */
  synchronized GitHubOutcome healthy(Call call) {
    return switch (call.action()) {
      case "CREATE" -> new GitHubOutcome.Ok(store(call.payload()).id());
      case "UPDATE" -> {
        for (int i = 0; i < runs.size(); i++) {
          if (runs.get(i).id() == call.checkRunId()) {
            runs.set(i, new StoredRun(call.checkRunId(), call.payload()));
            yield new GitHubOutcome.Ok(call.checkRunId());
          }
        }
        yield new GitHubOutcome.Permanent(404);
      }
      case "LIST" -> find(call.payload())
          .<GitHubOutcome>map(r -> new GitHubOutcome.Ok(r.id()))
          .orElseGet(GitHubOutcome.NotFound::new);
      default -> throw new IllegalArgumentException(call.action());
    };
  }

  /** Matches like the real list: same head SHA and check name, then exact {@code external_id}. */
  private synchronized Optional<StoredRun> find(CheckRunPayload p) {
    return runs.stream()
        .filter(r -> r.payload().headSha().equals(p.headSha()))
        .filter(r -> r.payload().checkName().equals(p.checkName()))
        .filter(r -> r.payload().externalId().equals(p.externalId()))
        .findFirst();
  }

  /** Stores a check run on the fake GitHub side and returns it. */
  synchronized StoredRun store(CheckRunPayload payload) {
    StoredRun r = new StoredRun(nextId++, payload);
    runs.add(r);
    return r;
  }

  private void sleep() {
    Duration d = latency;
    if (d.isZero()) return;
    try {
      Thread.sleep(d.toMillis());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  // ---- inspection

  synchronized List<Call> calls() {
    return List.copyOf(calls);
  }

  synchronized List<String> actions() {
    return calls.stream().map(Call::action).toList();
  }

  synchronized long count(String action) {
    return calls.stream().filter(c -> c.action().equals(action)).count();
  }

  synchronized long creates(String externalId) {
    return calls.stream()
        .filter(c -> c.action().equals("CREATE") && c.payload().externalId().equals(externalId))
        .count();
  }

  synchronized List<StoredRun> runs(String externalId) {
    return runs.stream().filter(r -> r.payload().externalId().equals(externalId)).toList();
  }
}
