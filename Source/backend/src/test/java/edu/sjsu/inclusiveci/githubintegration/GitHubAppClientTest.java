package edu.sjsu.inclusiveci.githubintegration;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import edu.sjsu.inclusiveci.githubintegration.GitHubOutcome.Ambiguous;
import edu.sjsu.inclusiveci.githubintegration.GitHubOutcome.NotFound;
import edu.sjsu.inclusiveci.githubintegration.GitHubOutcome.Ok;
import edu.sjsu.inclusiveci.githubintegration.GitHubOutcome.Permanent;
import edu.sjsu.inclusiveci.githubintegration.GitHubOutcome.Retryable;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
/**
 * G2: {@link GitHubAppClient} against a local JDK {@link HttpServer} on 127.0.0.1 (no internet,
 * no real credentials): token exchange, caching and refresh, request shapes and headers,
 * pagination, status mapping, timeouts, and that no token, JWT, key or response body leaks
 * (Req 6.1 to 6.3).
 */
@ExtendWith(OutputCaptureExtension.class)
class GitHubAppClientTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String APP_ID = "4242";
  private static final String TOKEN_PREFIX = "ghs_TEST_ONLY_TOKEN_MARKER_";
  private static final String BODY_MARKER = "BODY_MARKER_never_surface";
  private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
  private static final String CHECK_NAME = "InclusiveCI accessibility";
  private static final String EXTERNAL_ID = "inclusiveci:7c1f0c3e-4a4b-4d4e-9f00-000000000001:1";
  private static final Instant T0 = Instant.parse("2026-03-01T12:00:00Z");
  private static final CheckRunPayload PAYLOAD = new CheckRunPayload(
      77, "octo-org/demo.repo", SHA, CHECK_NAME, EXTERNAL_ID, "completed", "failure",
      "1 new accessibility problem", "Summary: ünïcode & <markup>");
  private static final String REPO = "/repos/octo-org/demo.repo";
  private static final String TOKEN_PATH = "/app/installations/77/access_tokens";
  record Recorded(String method, String path, String query, Headers headers, byte[] body) {
    String header(String name) {
      return headers.getFirst(name);
    }
    JsonNode json() throws IOException {
      return JSON.readTree(body);
    }
  }
  record Reply(int status, Map<String, String> headers, String body, long delayMs) {
    static Reply of(int status, String body) {
      return new Reply(status, Map.of(), body, 0);
    }
    Reply withHeaders(Map<String, String> h) {
      return new Reply(status, h, body, delayMs);
    }
    Reply delayed(long ms) {
      return new Reply(status, headers, body, ms);
    }
  }
  static final class MutableClock extends Clock {
    volatile Instant now = T0;
    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }
    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }
    @Override
    public Instant instant() {
      return now;
    }
  }
  private final List<Recorded> requests = new CopyOnWriteArrayList<>();
  private final List<GitHubOutcome> outcomes = new ArrayList<>();
  private final AtomicInteger tokensIssued = new AtomicInteger();
  private final MutableClock clock = new MutableClock();
  private volatile BiFunction<Recorded, Integer, Reply> tokenHandler;
  private volatile BiFunction<Recorded, Integer, Reply> apiHandler;
  private HttpServer server;
  private ExecutorService executor;
  private GitHubAppClient client;
  @BeforeEach
  void start() throws IOException {
    tokenHandler = (r, n) -> Reply.of(201, "{\"token\":\"" + TOKEN_PREFIX + tokensIssued.incrementAndGet()
        + "\",\"expires_at\":\"" + clock.now.plus(Duration.ofHours(1)) + "\",\"permissions\":{\"checks\":\"write\"}}");
    apiHandler = (r, n) -> Reply.of(500, "{\"message\":\"no handler " + BODY_MARKER + "\"}");
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    executor = Executors.newCachedThreadPool();
    server.setExecutor(executor);
    AtomicInteger apiCalls = new AtomicInteger();
    server.createContext("/", exchange -> handle(exchange, apiCalls));
    server.start();
    client = newClient(Duration.ofMillis(500));
  }
  @AfterEach
  void stop() {
    server.stop(0);
    executor.shutdownNow();
  }
  private GitHubAppClient newClient(Duration requestTimeout) {
    GitHubAppJwt jwt = new GitHubAppJwt(APP_ID, GitHubAppJwt.parsePkcs8Pem(GitHubTestKeys.pkcs8Pem(GitHubTestKeys.RSA_2048)));
    URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    return new GitHubAppClient(jwt, base, GitHubAppClient.httpClient(Duration.ofSeconds(2)), requestTimeout, clock);
  }
  private void handle(HttpExchange ex, AtomicInteger apiCalls) throws IOException {
    try (ex) {
      byte[] body = ex.getRequestBody().readAllBytes();
      Recorded r = new Recorded(ex.getRequestMethod(), ex.getRequestURI().getRawPath(),
          ex.getRequestURI().getRawQuery(), ex.getRequestHeaders(), body);
      requests.add(r);
      Reply reply = r.path().startsWith("/app/") ? tokenHandler.apply(r, 0) : apiHandler.apply(r, apiCalls.incrementAndGet());
      if (reply.delayMs() > 0) {
        try {
          Thread.sleep(reply.delayMs());
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return;
        }
      }
      reply.headers().forEach((k, v) -> ex.getResponseHeaders().add(k, v));
      ex.getResponseHeaders().add("Content-Type", "application/json");
      ex.getResponseHeaders().add("Connection", "close"); // no pooled connections: each request connects anew
      byte[] out = reply.body().getBytes(StandardCharsets.UTF_8);
      ex.sendResponseHeaders(reply.status(), out.length == 0 ? -1 : out.length);
      if (out.length > 0) {
        try (OutputStream os = ex.getResponseBody()) {
          os.write(out);
        }
      }
    } catch (IOException e) {
      // the client may have given up (timeout tests)
    }
  }
  private GitHubOutcome keep(GitHubOutcome o) {
    outcomes.add(o);
    return o;
  }
  private List<Recorded> tokenRequests() {
    return requests.stream().filter(r -> r.path().equals(TOKEN_PATH)).toList();
  }
  private List<Recorded> apiRequests() {
    return requests.stream().filter(r -> !r.path().startsWith("/app/")).toList();
  }
  private static void assertGitHubHeaders(Recorded r) {
    assertThat(r.header("Accept")).isEqualTo("application/vnd.github+json");
    assertThat(r.header("X-GitHub-Api-Version")).isEqualTo("2022-11-28");
    assertThat(r.header("User-Agent")).isEqualTo("InclusiveCI-backend");
  }
  private static String runs(int total, List<String> externalIds, long firstId) {
    String items = IntStream.range(0, externalIds.size())
        .mapToObj(i -> "{\"id\":" + (firstId + i) + ",\"name\":\"" + CHECK_NAME + "\",\"external_id\":\""
            + externalIds.get(i) + "\",\"output\":{\"summary\":\"" + BODY_MARKER + "\"}}")
        .collect(Collectors.joining(","));
    return "{\"total_count\":" + total + ",\"check_runs\":[" + items + "]}";
  }
  private static List<String> others(int n) {
    return IntStream.range(0, n).mapToObj(i -> "inclusiveci:other:" + i).toList();
  }
  // ---- token exchange and request shapes
  @Test
  void createExchangesAppJwtForInstallationTokenAndPostsTheCheckRun() throws Exception {
    apiHandler = (r, n) -> Reply.of(201, "{\"id\":9001,\"html_url\":\"" + BODY_MARKER + "\"}");
    assertThat(keep(client.create(PAYLOAD))).isEqualTo(new Ok(9001));
    assertThat(requests).hasSize(2);
    Recorded token = requests.get(0);
    assertThat(token.method()).isEqualTo("POST");
    assertThat(token.path()).isEqualTo(TOKEN_PATH);
    assertGitHubHeaders(token);
    assertThat(token.header("Authorization")).startsWith("Bearer ");
    String jwt = token.header("Authorization").substring("Bearer ".length());
    String[] parts = jwt.split("\\.");
    Signature s = Signature.getInstance("SHA256withRSA");
    s.initVerify(GitHubTestKeys.RSA_2048.getPublic());
    s.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
    assertThat(s.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
    JsonNode claims = JSON.readTree(Base64.getUrlDecoder().decode(parts[1]));
    assertThat(claims.get("iss").asText()).isEqualTo(APP_ID);
    assertThat(claims.get("iat").asLong()).isEqualTo(T0.getEpochSecond() - 60);
    assertThat(claims.get("exp").asLong()).isLessThanOrEqualTo(T0.getEpochSecond() + 600);
    Recorded create = requests.get(1);
    assertThat(create.method()).isEqualTo("POST");
    assertThat(create.path()).isEqualTo(REPO + "/check-runs");
    assertThat(create.query()).isNull();
    assertGitHubHeaders(create);
    assertThat(create.header("Authorization")).isEqualTo("Bearer " + TOKEN_PREFIX + 1);
    assertThat(create.header("Content-Type")).isEqualTo("application/json");
    assertThat(create.json()).isEqualTo(JSON.readTree("{\"name\":\"" + CHECK_NAME + "\",\"external_id\":\""
        + EXTERNAL_ID + "\",\"status\":\"completed\",\"conclusion\":\"failure\",\"completed_at\":\"" + T0
        + "\",\"output\":{\"title\":\"1 new accessibility problem\",\"summary\":\"Summary: ünïcode & <markup>\"},"
        + "\"head_sha\":\"" + SHA + "\"}"));
  }
  @Test
  void updatePatchesTheCheckRunById() throws Exception {
    apiHandler = (r, n) -> Reply.of(200, "");
    assertThat(keep(client.update(555, PAYLOAD))).isEqualTo(new Ok(555));
    Recorded patch = apiRequests().get(0);
    assertThat(patch.method()).isEqualTo("PATCH");
    assertThat(patch.path()).isEqualTo(REPO + "/check-runs/555");
    assertGitHubHeaders(patch);
    assertThat(patch.header("Authorization")).isEqualTo("Bearer " + TOKEN_PREFIX + 1);
    JsonNode body = patch.json();
    assertThat(body.has("head_sha")).isFalse();
    assertThat(body.get("external_id").asText()).isEqualTo(EXTERNAL_ID);
    assertThat(body.get("status").asText()).isEqualTo("completed");
    assertThat(body.get("conclusion").asText()).isEqualTo("failure");
    assertThat(body.at("/output/title").asText()).isEqualTo("1 new accessibility problem");
  }
  @Test
  void installationTokenIsCachedUntil60SecondsBeforeExpiryThenRefreshed() {
    apiHandler = (r, n) -> Reply.of(200, "{}");
    client.update(1, PAYLOAD);
    clock.now = T0.plus(Duration.ofMinutes(10));
    client.update(1, PAYLOAD);
    clock.now = T0.plus(Duration.ofHours(1)).minusSeconds(61);
    client.update(1, PAYLOAD);
    assertThat(tokenRequests()).hasSize(1);
    clock.now = T0.plus(Duration.ofHours(1)).minusSeconds(60);
    client.update(1, PAYLOAD);
    assertThat(tokenRequests()).hasSize(2);
    List<String> auth = apiRequests().stream().map(r -> r.header("Authorization")).toList();
    assertThat(auth).containsExactly(
        "Bearer " + TOKEN_PREFIX + 1, "Bearer " + TOKEN_PREFIX + 1, "Bearer " + TOKEN_PREFIX + 1, "Bearer " + TOKEN_PREFIX + 2);
    // the refreshed exchange used a fresh JWT
    assertThat(tokenRequests().get(0).header("Authorization")).isNotEqualTo(tokenRequests().get(1).header("Authorization"));
  }
  // ---- list and pagination
  @Test
  void findPaginatesUpToThreePagesAndAdoptsTheMatchingExternalId() {
    apiHandler = (r, n) -> switch (n) {
      case 1 -> Reply.of(200, runs(250, others(100), 1000));
      case 2 -> Reply.of(200, runs(250, others(100), 2000));
      default -> Reply.of(200, runs(250, List.of("inclusiveci:other:x", EXTERNAL_ID), 3333));
    };
    assertThat(keep(client.findByExternalId(PAYLOAD))).isEqualTo(new Ok(3334));
    List<Recorded> lists = apiRequests();
    assertThat(lists).hasSize(3);
    for (int i = 0; i < 3; i++) {
      Recorded r = lists.get(i);
      assertThat(r.method()).isEqualTo("GET");
      assertThat(r.path()).isEqualTo(REPO + "/commits/" + SHA + "/check-runs");
      assertThat(r.query()).isEqualTo("check_name=InclusiveCI%20accessibility&filter=all&per_page=100&page=" + (i + 1));
      assertThat(r.header("Authorization")).isEqualTo("Bearer " + TOKEN_PREFIX + 1);
      assertGitHubHeaders(r);
    }
    assertThat(tokenRequests()).hasSize(1);
  }
  @Test
  void findStopsAfterThreeFullPagesAndAfterAShortPage() {
    apiHandler = (r, n) -> Reply.of(200, runs(1000, others(100), n * 1000L));
    assertThat(keep(client.findByExternalId(PAYLOAD))).isEqualTo(new NotFound());
    assertThat(apiRequests()).hasSize(3);
    requests.clear();
    apiHandler = (r, n) -> Reply.of(200, runs(2, others(2), 1));
    assertThat(keep(client.findByExternalId(PAYLOAD))).isEqualTo(new NotFound());
    assertThat(apiRequests()).hasSize(1);
    requests.clear();
    apiHandler = (r, n) -> Reply.of(200, runs(0, List.of(), 1));
    assertThat(keep(client.findByExternalId(PAYLOAD))).isEqualTo(new NotFound());
    assertThat(apiRequests()).hasSize(1);
  }
  // ---- status mapping
  @Test
  void rateLimitsAreRetryableWithRetryAfterOrRateLimitReset() {
    String reset = String.valueOf(T0.getEpochSecond() + 120);
    apiHandler = (r, n) -> Reply.of(429, BODY_MARKER).withHeaders(Map.of("Retry-After", "42"));
    assertThat(keep(client.create(PAYLOAD))).isEqualTo(new Retryable(429, Duration.ofSeconds(42)));
    assertThat(keep(client.update(5, PAYLOAD))).isEqualTo(new Retryable(429, Duration.ofSeconds(42)));
    apiHandler = (r, n) -> Reply.of(403, BODY_MARKER)
        .withHeaders(Map.of("x-ratelimit-remaining", "0", "x-ratelimit-reset", reset));
    assertThat(keep(client.create(PAYLOAD))).isEqualTo(new Retryable(403, Duration.ofSeconds(120)));
    assertThat(keep(client.findByExternalId(PAYLOAD))).isEqualTo(new Retryable(403, Duration.ofSeconds(120)));
    apiHandler = (r, n) -> Reply.of(403, BODY_MARKER).withHeaders(Map.of("Retry-After", "7"));
    assertThat(keep(client.update(5, PAYLOAD))).isEqualTo(new Retryable(403, Duration.ofSeconds(7)));
    apiHandler = (r, n) -> Reply.of(429, BODY_MARKER).withHeaders(Map.of("Retry-After", "999999"));
    assertThat(keep(client.update(5, PAYLOAD))).isEqualTo(new Retryable(429, Duration.ofHours(1)));
    apiHandler = (r, n) -> Reply.of(429, BODY_MARKER);
    assertThat(keep(client.update(5, PAYLOAD))).isEqualTo(new Retryable(429, null));
  }
  @Test
  void serverErrorsAreAmbiguousForCreateAndRetryableOtherwise() {
    apiHandler = (r, n) -> Reply.of(502, BODY_MARKER);
    assertThat(keep(client.create(PAYLOAD))).isEqualTo(new Ambiguous(Ambiguous.Reason.SERVER_ERROR, 502));
    apiHandler = (r, n) -> Reply.of(503, BODY_MARKER).withHeaders(Map.of("Retry-After", "3"));
    assertThat(keep(client.update(5, PAYLOAD))).isEqualTo(new Retryable(503, Duration.ofSeconds(3)));
    apiHandler = (r, n) -> Reply.of(500, BODY_MARKER);
    assertThat(keep(client.findByExternalId(PAYLOAD))).isEqualTo(new Retryable(500, null));
    apiHandler = (r, n) -> Reply.of(201, "not json " + BODY_MARKER);
    assertThat(keep(client.create(PAYLOAD))).isEqualTo(new Ambiguous(Ambiguous.Reason.CLIENT_FAILURE));
  }
  @Test
  void permanentClientErrorsAndA401DropsTheCachedToken() {
    for (int status : new int[] {401, 403, 404, 422}) {
      apiHandler = (r, n) -> Reply.of(status, "{\"message\":\"" + BODY_MARKER + "\"}");
      assertThat(keep(client.create(PAYLOAD))).isEqualTo(new Permanent(status));
      assertThat(keep(client.update(9, PAYLOAD))).isEqualTo(new Permanent(status));
      assertThat(keep(client.findByExternalId(PAYLOAD))).isEqualTo(new Permanent(status));
    }
    // each 401 dropped the token: one exchange at the start, one after each of the three 401s
    assertThat(tokenRequests()).hasSize(4);
  }
  @Test
  void tokenExchangeFailuresStopBeforeTheApiCall() {
    tokenHandler = (r, n) -> Reply.of(401, "{\"message\":\"" + BODY_MARKER + "\"}");
    assertThat(keep(client.create(PAYLOAD))).isEqualTo(new Permanent(401));
    tokenHandler = (r, n) -> Reply.of(404, BODY_MARKER);
    assertThat(keep(client.findByExternalId(PAYLOAD))).isEqualTo(new Permanent(404));
    // nothing was created, so a failed exchange is retryable even for a create
    tokenHandler = (r, n) -> Reply.of(500, BODY_MARKER);
    assertThat(keep(client.create(PAYLOAD))).isEqualTo(new Retryable(500, null));
    tokenHandler = (r, n) -> Reply.of(201, "{\"token\":\"\"}");
    assertThat(keep(client.create(PAYLOAD))).isEqualTo(new Retryable(201, null));
    assertThat(apiRequests()).isEmpty();
  }
  @Test
  void timeoutIsAmbiguousForCreateAndRetryableForUpdateListAndTokenExchange() {
    apiHandler = (r, n) -> Reply.of(201, "{\"id\":1}").delayed(1500);
    assertThat(keep(client.create(PAYLOAD))).isEqualTo(new Ambiguous(Ambiguous.Reason.TIMEOUT));
    assertThat(keep(client.update(5, PAYLOAD))).isEqualTo(Retryable.noResponse());
    assertThat(keep(client.findByExternalId(PAYLOAD))).isEqualTo(Retryable.noResponse());
    GitHubAppClient fresh = newClient(Duration.ofMillis(500));
    tokenHandler = (r, n) -> Reply.of(201, "{}").delayed(1500);
    assertThat(keep(fresh.create(PAYLOAD))).isEqualTo(Retryable.noResponse());
  }
  @Test
  void refusedConnectionIsRetryableEvenForCreate() {
    apiHandler = (r, n) -> Reply.of(200, "{}");
    client.update(1, PAYLOAD); // caches the token
    server.stop(0);
    assertThat(keep(client.create(PAYLOAD))).isEqualTo(Retryable.noResponse());
    assertThat(keep(client.update(1, PAYLOAD))).isEqualTo(Retryable.noResponse());
  }
  // ---- configuration and secrecy
  @Test
  void apiBaseUrlMustBeHttpsOrLoopbackHttp() {
    assertThat(GitHubAppClient.apiBase("https://api.github.com/")).isEqualTo("https://api.github.com");
    assertThat(GitHubAppClient.apiBase("https://ghe.example/api/v3")).isEqualTo("https://ghe.example/api/v3");
    assertThat(GitHubAppClient.apiBase("http://127.0.0.1:8080")).isEqualTo("http://127.0.0.1:8080");
    for (String bad : new String[] {"http://api.github.com", "ftp://x", "https://u:p@api.github.com", "https://a?x=1", "nonsense"}) {
      assertThatThrownBy(() -> GitHubAppClient.apiBase(bad)).isInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith("inclusiveci.github.api-url");
    }
    assertThatThrownBy(() -> client.create(new CheckRunPayload(77, "octo/../x", SHA, CHECK_NAME, EXTERNAL_ID,
        "completed", "success", "t", "s"))).isInstanceOf(IllegalArgumentException.class);
    assertThat(requests).isEmpty();
  }
  @Test
  void noTokenJwtKeyOrResponseBodyInOutcomesExceptionsOrLogs(CapturedOutput output) {
    apiHandler = (r, n) -> switch (n % 4) {
      case 1 -> Reply.of(201, "{\"id\":1,\"token\":\"" + TOKEN_PREFIX + "x\",\"m\":\"" + BODY_MARKER + "\"}");
      case 2 -> Reply.of(422, "{\"message\":\"" + BODY_MARKER + "\"}");
      case 3 -> Reply.of(503, BODY_MARKER);
      default -> Reply.of(401, BODY_MARKER);
    };
    for (int i = 0; i < 2; i++) {
      keep(client.create(PAYLOAD));
      keep(client.update(3, PAYLOAD));
      keep(client.findByExternalId(PAYLOAD));
      keep(client.create(PAYLOAD));
    }
    tokenHandler = (r, n) -> Reply.of(500, BODY_MARKER);
    keep(client.create(PAYLOAD));
    assertThat(output.getAll()).contains("GitHub installation token obtained for installation 77");
    List<String> jwts = tokenRequests().stream().map(r -> r.header("Authorization").substring(7)).toList();
    String pemLine = GitHubTestKeys.pkcs8Pem(GitHubTestKeys.RSA_2048).split("\n")[3];
    List<String> surfaced = new ArrayList<>();
    surfaced.add(output.getAll());
    surfaced.add(client.toString());
    outcomes.forEach(o -> surfaced.add(o + " " + o.code() + " " + o.httpStatus()));
    try {
      client.update(0, PAYLOAD);
    } catch (IllegalArgumentException e) {
      surfaced.add(e.toString());
    }
    assertThat(outcomes).hasSize(9);
    for (String s : surfaced) {
      assertThat(s).doesNotContain(TOKEN_PREFIX).doesNotContain(BODY_MARKER).doesNotContain(pemLine);
      for (String jwt : jwts) assertThat(s).doesNotContain(jwt).doesNotContain(jwt.split("\\.")[2]);
    }
  }
}
