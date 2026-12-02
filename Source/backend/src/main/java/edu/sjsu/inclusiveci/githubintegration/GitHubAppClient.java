package edu.sjsu.inclusiveci.githubintegration;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
/**
 * The real {@link GitHubClient} (Req 6.1 to 6.3): GitHub App installation authentication over the
 * JDK {@link HttpClient}.
 *
 * <ul>
 *   <li>Authentication: a {@link GitHubAppJwt} is exchanged with {@code POST
 *       /app/installations/{id}/access_tokens} for an installation token, cached per installation
 *       until {@value #TOKEN_REFRESH_MARGIN_SECONDS} s before its {@code expires_at}. A 401 from
 *       the API drops the cached token.
 *   <li>Calls: create {@code POST /repos/{owner}/{repo}/check-runs}; update {@code PATCH
 *       /repos/{owner}/{repo}/check-runs/{id}}; find {@code GET
 *       /repos/{owner}/{repo}/commits/{sha}/check-runs?check_name=…&filter=all&per_page=100&page=n}
 *       for at most {@value #MAX_PAGES} pages (a match beyond page 3 is reported as not found).
 *   <li>Every request has {@code Accept: application/vnd.github+json}, {@code
 *       X-GitHub-Api-Version: 2022-11-28} and a {@code User-Agent}; the client has a connect
 *       timeout, every request a request timeout, and the whole exchange including the body is
 *       bounded by both timeouts and by {@value #MAX_BODY_BYTES} bytes. Redirects are not followed,
 *       so the token is sent only to the configured API base URL.
 *   <li>Mapping: 2xx → {@link GitHubOutcome.Ok}; 429, 403 with {@code x-ratelimit-remaining: 0} or
 *       {@code Retry-After}, 408, 1xx/3xx → {@link GitHubOutcome.Retryable} with the server's
 *       {@code Retry-After} or {@code x-ratelimit-reset}; other 4xx (401, 403, 404, 422, …) →
 *       {@link GitHubOutcome.Permanent}. For a create, which is not idempotent, a 5xx, a request
 *       timeout, an I/O error after connecting, or a 2xx without a readable ID → {@link
 *       GitHubOutcome.Ambiguous}; for token exchange, update and list these are retryable. A
 *       connection that was never established is retryable for every call.
 * </ul>
 *
 * <p>Outcomes carry only statuses, IDs and fixed reasons. Response bodies, tokens, the JWT and the
 * key never reach outcomes, exceptions or logs; logs carry installation IDs and statuses only.
 */
final class GitHubAppClient implements GitHubClient {
  static final String DEFAULT_API_URL = "https://api.github.com";
  static final String API_VERSION = "2022-11-28";
  static final String USER_AGENT = "InclusiveCI-backend";
  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
  static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
  static final long TOKEN_REFRESH_MARGIN_SECONDS = 60;
  static final int PER_PAGE = 100;
  static final int MAX_PAGES = 3;
  static final int MAX_BODY_BYTES = 16 * 1024 * 1024;
  static final Duration MAX_RETRY_AFTER = Duration.ofHours(1);
  private static final Logger log = LoggerFactory.getLogger(GitHubAppClient.class);
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,100}");
  private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
  /** What a request does; a create is the only call whose repetition is not harmless. */
  private enum Kind {
    TOKEN,
    CREATE,
    UPDATE,
    LIST
  }
  private record Response(int status, HttpHeaders headers, byte[] body) {
    boolean ok() {
      return status >= 200 && status <= 299;
    }
  }
  private record InstallationToken(String value, Instant expiresAt) {
    @Override
    public String toString() {
      return "InstallationToken[expiresAt=" + expiresAt + "]";
    }
  }
  /** Ends a call early with the outcome to report. No message, cause or stack trace. */
  private static final class Stop extends Exception {
    final transient GitHubOutcome outcome;
    Stop(GitHubOutcome outcome) {
      super(null, null, false, false);
      this.outcome = outcome;
    }
  }
  private final GitHubAppJwt jwt;
  private final String apiBase;
  private final HttpClient http;
  private final Duration requestTimeout;
  private final Duration exchangeDeadline;
  private final Clock clock;
  private final Map<Long, InstallationToken> tokens = new ConcurrentHashMap<>();
  GitHubAppClient(GitHubAppJwt jwt, URI apiBase, HttpClient http, Duration requestTimeout, Clock clock) {
    this.jwt = Objects.requireNonNull(jwt, "jwt");
    this.apiBase = apiBase(Objects.requireNonNull(apiBase, "apiBase").toString());
    this.http = Objects.requireNonNull(http, "http");
    this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout");
    this.exchangeDeadline = http.connectTimeout().orElse(CONNECT_TIMEOUT).plus(requestTimeout);
    this.clock = Objects.requireNonNull(clock, "clock");
  }
  /** A client with the default timeouts (10 s connect, 20 s request). */
  static GitHubAppClient create(GitHubAppJwt jwt, URI apiBase, Clock clock) {
    return new GitHubAppClient(jwt, apiBase, httpClient(CONNECT_TIMEOUT), REQUEST_TIMEOUT, clock);
  }
  /** JDK client with a connect timeout that never follows redirects. */
  static HttpClient httpClient(Duration connectTimeout) {
    return HttpClient.newBuilder()
        .connectTimeout(connectTimeout)
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
  }
  /**
   * Validates and normalizes {@code inclusiveci.github.api-url}: {@code https}, or {@code http} to
   * a loopback host only (local test stubs), without user info, query or fragment; trailing
   * slashes are removed. GitHub Enterprise Server bases such as {@code https://host/api/v3} work.
   */
  static String apiBase(String url) {
    URI u;
    try {
      u = new URI(Objects.requireNonNull(url, "url").trim());
    } catch (java.net.URISyntaxException e) {
      throw new IllegalArgumentException("inclusiveci.github.api-url: not a valid URI");
    }
    String scheme = u.getScheme();
    String host = u.getHost();
    boolean loopback = "127.0.0.1".equals(host) || "localhost".equals(host) || "[::1]".equals(host);
    if (host == null || !("https".equals(scheme) || ("http".equals(scheme) && loopback))) {
      throw new IllegalArgumentException("inclusiveci.github.api-url: must be an https URL (http only for loopback)");
    }
    if (u.getRawUserInfo() != null || u.getRawQuery() != null || u.getRawFragment() != null) {
      throw new IllegalArgumentException("inclusiveci.github.api-url: must not contain user info, query or fragment");
    }
    String s = u.toString();
    while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
    return s;
  }
  @Override
  public GitHubOutcome create(CheckRunPayload payload) {
    String repo = repoPath(payload);
    try {
      String token = token(payload.installationId());
      ObjectNode body = checkRunBody(payload);
      body.put("head_sha", headSha(payload));
      Response r = send(Kind.CREATE, post(authorized(repo + "/check-runs", token), body));
      if (!r.ok()) return failure(Kind.CREATE, r, payload.installationId(), token);
      Long id = id(parse(r.body));
      return id != null ? new GitHubOutcome.Ok(id) : new GitHubOutcome.Ambiguous(GitHubOutcome.Ambiguous.Reason.CLIENT_FAILURE);
    } catch (Stop s) {
      return s.outcome;
    }
  }
  @Override
  public GitHubOutcome update(long checkRunId, CheckRunPayload payload) {
    if (checkRunId < 1) throw new IllegalArgumentException("checkRunId: must be at least 1");
    String repo = repoPath(payload);
    try {
      String token = token(payload.installationId());
      HttpRequest.Builder b = authorized(repo + "/check-runs/" + checkRunId, token);
      Response r = send(Kind.UPDATE, json(b, checkRunBody(payload), "PATCH"));
      return r.ok() ? new GitHubOutcome.Ok(checkRunId) : failure(Kind.UPDATE, r, payload.installationId(), token);
    } catch (Stop s) {
      return s.outcome;
    }
  }
  @Override
  public GitHubOutcome findByExternalId(CheckRunPayload payload) {
    String repo = repoPath(payload);
    String query = "?check_name=" + URLEncoder.encode(payload.checkName(), StandardCharsets.UTF_8).replace("+", "%20")
        + "&filter=all&per_page=" + PER_PAGE + "&page=";
    String path = repo + "/commits/" + headSha(payload) + "/check-runs" + query;
    try {
      String token = token(payload.installationId());
      for (int page = 1; page <= MAX_PAGES; page++) {
        Response r = send(Kind.LIST, authorized(path + page, token).GET());
        if (!r.ok()) return failure(Kind.LIST, r, payload.installationId(), token);
        JsonNode root = parse(r.body);
        JsonNode runs = root == null ? null : root.get("check_runs");
        if (runs == null || !runs.isArray()) return new GitHubOutcome.Retryable(r.status, null);
        for (JsonNode run : runs) {
          JsonNode ext = run.get("external_id");
          Long id = id(run);
          if (ext != null && ext.isTextual() && payload.externalId().equals(ext.asText()) && id != null) {
            return new GitHubOutcome.Ok(id);
          }
        }
        long total = root.path("total_count").asLong(Long.MAX_VALUE);
        if (runs.size() < PER_PAGE || (long) page * PER_PAGE >= total) break;
      }
      return new GitHubOutcome.NotFound();
    } catch (Stop s) {
      return s.outcome;
    }
  }
  // ---- authentication
  private String token(long installationId) throws Stop {
    if (installationId < 1) throw new IllegalArgumentException("installationId: must be at least 1");
    Instant now = clock.instant();
    InstallationToken cached = tokens.get(installationId);
    if (cached != null && now.isBefore(cached.expiresAt().minusSeconds(TOKEN_REFRESH_MARGIN_SECONDS))) {
      return cached.value();
    }
    HttpRequest.Builder b = authorized("/app/installations/" + installationId + "/access_tokens", jwt.create(now))
        .POST(HttpRequest.BodyPublishers.noBody());
    Response r = send(Kind.TOKEN, b);
    if (!r.ok()) {
      log.warn("GitHub installation token exchange for installation {} returned HTTP {}", installationId, r.status);
      throw new Stop(failure(Kind.TOKEN, r, installationId, null));
    }
    JsonNode root = parse(r.body);
    JsonNode value = root == null ? null : root.get("token");
    JsonNode expires = root == null ? null : root.get("expires_at");
    Instant expiresAt = null;
    if (expires != null && expires.isTextual()) {
      try {
        expiresAt = Instant.parse(expires.asText());
      } catch (DateTimeParseException e) {
        expiresAt = null;
      }
    }
    if (value == null || !value.isTextual() || value.asText().isBlank() || expiresAt == null) {
      log.warn("GitHub installation token response for installation {} was not usable", installationId);
      throw new Stop(new GitHubOutcome.Retryable(r.status, null));
    }
    tokens.put(installationId, new InstallationToken(value.asText(), expiresAt));
    log.info("GitHub installation token obtained for installation {} (expires {})", installationId, expiresAt);
    return value.asText();
  }
  // ---- requests
  private HttpRequest.Builder authorized(String path, String bearer) {
    return HttpRequest.newBuilder(URI.create(apiBase + path))
        .timeout(requestTimeout)
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", API_VERSION)
        .header("User-Agent", USER_AGENT)
        .header("Authorization", "Bearer " + bearer);
  }
  private static HttpRequest.Builder post(HttpRequest.Builder b, ObjectNode body) {
    return json(b, body, "POST");
  }
  private static HttpRequest.Builder json(HttpRequest.Builder b, ObjectNode body, String method) {
    byte[] bytes;
    try {
      bytes = JSON.writeValueAsBytes(body);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("check run body could not be serialized");
    }
    return b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofByteArray(bytes));
  }
  private ObjectNode checkRunBody(CheckRunPayload p) {
    ObjectNode body = JSON.createObjectNode();
    body.put("name", p.checkName());
    body.put("external_id", p.externalId());
    body.put("status", p.status());
    body.put("conclusion", p.conclusion());
    body.put("completed_at", clock.instant().truncatedTo(ChronoUnit.SECONDS).toString());
    ObjectNode output = body.putObject("output");
    output.put("title", p.title());
    output.put("summary", p.summary());
    return body;
  }
  /**
   * Sends one request and reads the bounded body. Failures without a usable response end the call
   * with the outcome for {@code kind}; exception messages are discarded.
   */
  private Response send(Kind kind, HttpRequest.Builder builder) throws Stop {
    CompletableFuture<HttpResponse<byte[]>> future =
        http.sendAsync(builder.build(), info -> new LimitedBody(MAX_BODY_BYTES));
    try {
      HttpResponse<byte[]> resp = future.get(exchangeDeadline.toMillis(), TimeUnit.MILLISECONDS);
      return new Response(resp.statusCode(), resp.headers(), resp.body());
    } catch (TimeoutException e) {
      future.cancel(true);
      throw new Stop(kind == Kind.CREATE
          ? new GitHubOutcome.Ambiguous(GitHubOutcome.Ambiguous.Reason.TIMEOUT)
          : GitHubOutcome.Retryable.noResponse());
    } catch (InterruptedException e) {
      future.cancel(true);
      Thread.currentThread().interrupt();
      throw new Stop(kind == Kind.CREATE
          ? new GitHubOutcome.Ambiguous(GitHubOutcome.Ambiguous.Reason.CLIENT_FAILURE)
          : GitHubOutcome.Retryable.noResponse());
    } catch (ExecutionException | CancellationException e) {
      Throwable cause = e.getCause();
      while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
        cause = cause.getCause();
      }
      throw new Stop(noResponse(kind, cause));
    }
  }
  private static GitHubOutcome noResponse(Kind kind, Throwable cause) {
    if (cause instanceof HttpConnectTimeoutException || cause instanceof ConnectException) {
      return GitHubOutcome.Retryable.noResponse(); // never connected, so nothing was sent
    }
    if (kind != Kind.CREATE) return GitHubOutcome.Retryable.noResponse();
    GitHubOutcome.Ambiguous.Reason reason = cause instanceof HttpTimeoutException
        ? GitHubOutcome.Ambiguous.Reason.TIMEOUT
        : cause instanceof IOException
            ? GitHubOutcome.Ambiguous.Reason.CONNECTION_ERROR
            : GitHubOutcome.Ambiguous.Reason.CLIENT_FAILURE;
    return new GitHubOutcome.Ambiguous(reason);
  }
  /** Maps a non-2xx response; the body is ignored. A 401 drops the cached installation token. */
  private GitHubOutcome failure(Kind kind, Response r, long installationId, String token) {
    int s = r.status;
    if (s == 401 && token != null) tokens.computeIfPresent(installationId, (k, t) -> t.value().equals(token) ? null : t);
    Duration retryAfter = retryAfter(r.headers);
    GitHubOutcome outcome;
    if (s == 429 || s == 408) {
      outcome = new GitHubOutcome.Retryable(s, retryAfter);
    } else if (s == 403 && rateLimited(r.headers)) {
      outcome = new GitHubOutcome.Retryable(s, retryAfter);
    } else if (s >= 500 && s <= 599) {
      outcome = kind == Kind.CREATE
          ? new GitHubOutcome.Ambiguous(GitHubOutcome.Ambiguous.Reason.SERVER_ERROR, s)
          : new GitHubOutcome.Retryable(s, retryAfter);
    } else if (s >= 400 && s <= 499) {
      outcome = new GitHubOutcome.Permanent(s);
    } else if (s >= 100 && s <= 599) {
      outcome = new GitHubOutcome.Retryable(s, null); // 1xx or an unfollowed redirect: not processed
    } else {
      outcome = kind == Kind.CREATE
          ? new GitHubOutcome.Ambiguous(GitHubOutcome.Ambiguous.Reason.SERVER_ERROR)
          : GitHubOutcome.Retryable.noResponse();
    }
    if (kind != Kind.TOKEN) log.debug("GitHub {} returned HTTP {}", kind, s);
    return outcome;
  }
  private static boolean rateLimited(HttpHeaders h) {
    return h.firstValue("x-ratelimit-remaining").map(v -> v.trim().equals("0")).orElse(false)
        || h.firstValue("retry-after").isPresent();
  }
  /**
   * {@code Retry-After} (seconds or HTTP date), otherwise {@code x-ratelimit-reset} (epoch
   * seconds) when {@code x-ratelimit-remaining} is 0; clamped to 0 … {@link #MAX_RETRY_AFTER};
   * {@code null} when absent or unreadable.
   */
  private Duration retryAfter(HttpHeaders h) {
    Instant now = clock.instant();
    Optional<String> ra = h.firstValue("retry-after").map(String::trim);
    Duration d = null;
    if (ra.isPresent()) {
      String v = ra.get();
      if (v.matches("\\d{1,10}")) {
        d = Duration.ofSeconds(Long.parseLong(v));
      } else {
        try {
          d = Duration.between(now, ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
        } catch (DateTimeParseException e) {
          d = null;
        }
      }
    } else if (h.firstValue("x-ratelimit-remaining").map(v -> v.trim().equals("0")).orElse(false)) {
      String reset = h.firstValue("x-ratelimit-reset").map(String::trim).orElse("");
      if (reset.matches("\\d{1,12}")) d = Duration.between(now, Instant.ofEpochSecond(Long.parseLong(reset)));
    }
    if (d == null) return null;
    if (d.isNegative()) return Duration.ZERO;
    return d.compareTo(MAX_RETRY_AFTER) > 0 ? MAX_RETRY_AFTER : d;
  }
  // ---- parsing and validation
  private static JsonNode parse(byte[] body) {
    if (body == null || body.length == 0) return null;
    try {
      return JSON.readTree(body);
    } catch (IOException e) {
      return null; // the body is never surfaced
    }
  }
  private static Long id(JsonNode node) {
    JsonNode id = node == null ? null : node.get("id");
    return id != null && id.canConvertToLong() && id.isIntegralNumber() && id.asLong() >= 1 ? id.asLong() : null;
  }
  private static String repoPath(CheckRunPayload p) {
    String[] parts = p.repositoryFullName().split("/", -1);
    if (parts.length != 2 || !validName(parts[0]) || !validName(parts[1])) {
      throw new IllegalArgumentException("repositoryFullName: must be owner/name");
    }
    return "/repos/" + parts[0] + "/" + parts[1];
  }
  private static boolean validName(String s) {
    return NAME.matcher(s).matches() && !s.equals(".") && !s.equals("..");
  }
  private static String headSha(CheckRunPayload p) {
    if (!SHA.matcher(p.headSha()).matches()) throw new IllegalArgumentException("headSha: must be 40 lowercase hex");
    return p.headSha();
  }
  @Override
  public String toString() {
    return "GitHubAppClient[apiBase=" + apiBase + ", appId=" + jwt.appId() + "]";
  }
  /** Collects a response body up to {@code limit} bytes; a longer body fails the exchange. */
  private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
    private final int limit;
    private final CompletableFuture<byte[]> result = new CompletableFuture<>();
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private Flow.Subscription subscription;
    LimitedBody(int limit) {
      this.limit = limit;
    }
    @Override
    public CompletionStage<byte[]> getBody() {
      return result;
    }
    @Override
    public void onSubscribe(Flow.Subscription s) {
      subscription = s;
      s.request(Long.MAX_VALUE);
    }
    @Override
    public void onNext(List<ByteBuffer> items) {
      if (result.isDone()) return;
      for (ByteBuffer b : items) {
        if ((long) out.size() + b.remaining() > limit) {
          subscription.cancel();
          result.completeExceptionally(new IOException("response body too large"));
          return;
        }
        byte[] chunk = new byte[b.remaining()];
        b.get(chunk);
        out.write(chunk, 0, chunk.length);
      }
    }
    @Override
    public void onError(Throwable t) {
      result.completeExceptionally(t);
    }
    @Override
    public void onComplete() {
      result.complete(out.toByteArray());
    }
  }
}
