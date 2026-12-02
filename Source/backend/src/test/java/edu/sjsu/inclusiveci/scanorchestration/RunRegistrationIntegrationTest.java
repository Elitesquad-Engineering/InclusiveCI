package edu.sjsu.inclusiveci.scanorchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.sjsu.inclusiveci.DatabaseSpringTest;
import edu.sjsu.inclusiveci.DatabaseTestSupport;
import edu.sjsu.inclusiveci.findingevaluation.TrustedContracts;
import edu.sjsu.inclusiveci.githubintegration.CheckPublicationQueue;
import edu.sjsu.inclusiveci.githubintegration.PublishCheckCommand;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/**
 * D2, D3, D4, D14: {@code POST /api/v1/runs} through MockMvc against the real PostgreSQL test
 * database (Req 3.1 to 3.5). Every test uses a random repository ID and run UUID, so tests do not
 * see each other's rows.
 */
class RunRegistrationIntegrationTest extends DatabaseSpringTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String TRUSTED_MANIFEST_SHA256 =
      "80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac";
  private static final String OPERATOR = "Bearer " + TEST_OPERATOR_TOKEN;

  @Autowired WebApplicationContext context;
  @Autowired JdbcClient jdbc;
  @Autowired TransactionTemplate tx;
  @Autowired CheckPublicationQueue queue;
  @Autowired TrustedContracts contracts;

  private MockMvc mvc;
  private long repositoryId;

  @BeforeEach
  void setUp() {
    mvc = MockMvcBuilders.webAppContextSetup(context).build();
    repositoryId = ThreadLocalRandom.current().nextLong(1, 1_000_000_000_000L);
  }

  // ---- registration happy path and environment ----

  @Test
  void applicationUsesTheTestDatabaseAsTheAppRoleAndTheTrustedManifest() {
    Map<String, Object> row = jdbc.sql("SELECT current_database() AS db, current_user AS usr").query().singleRow();
    assertEquals(DatabaseTestSupport.testDatabaseName(), row.get("db"));
    assertEquals(DatabaseTestSupport.appUser(), row.get("usr"));
    assertEquals(TRUSTED_MANIFEST_SHA256, contracts.manifestSha256());
  }

  @Test
  void validRegistrationStoresEveryTrustedFieldAndReturnsATokenStoredOnlyAsSha256() throws Exception {
    String runId = UUID.randomUUID().toString();
    Map<String, Object> body = registration(runId, 1, 7, sha('1'));
    // A client-supplied comparison identity is not a registration field and must be ignored.
    body.put("expectedComparison", Map.of("headSha", sha('9'), "runId", UUID.randomUUID().toString()));
    MockHttpServletResponse res = postRuns(OPERATOR, body);

    assertEquals(201, res.getStatus(), res.getContentAsString());
    assertEquals("no-store", res.getHeader(HttpHeaders.CACHE_CONTROL));
    JsonNode json = JSON.readTree(res.getContentAsByteArray());
    assertEquals(runId, json.get("runId").textValue());
    assertEquals(1, json.get("attempt").intValue());
    String token = json.get("uploadToken").textValue();
    assertTrue(token.matches("^[A-Za-z0-9_-]{43}$"), "base64url of 32 random bytes");

    Map<String, Object> row = runRow(runId, 1);
    assertEquals(repositoryId, row.get("repository_id"));
    assertEquals("octo-org/web-app", row.get("repository_full_name"));
    assertEquals(4242L, row.get("installation_id"));
    assertEquals(7, row.get("pull_request_number"));
    assertEquals("MERGE_BASE", row.get("base_selection"));
    assertEquals(sha('a'), row.get("base_sha"));
    assertEquals(sha('1'), row.get("head_sha"));
    assertEquals(TRUSTED_MANIFEST_SHA256, row.get("manifest_sha256"));
    assertEquals(sha256('c'), row.get("configuration_hash"));
    assertEquals(sha('e'), row.get("scanner_revision"));
    assertEquals(TokenAuth.sha256Hex(token), row.get("upload_token_sha256"));
    assertNull(row.get("superseded_at"));
    assertFalse(row.values().stream().anyMatch(v -> v != null && v.toString().contains(token)), "clear token stored");
  }

  // ---- D2: operator authentication ----

  @Test
  void d2MissingOrWrongOperatorTokenReturns401AndStoresNothing() throws Exception {
    String runId = UUID.randomUUID().toString();
    Map<String, Object> body = registration(runId, 1, 1, sha('1'));
    List<String> rejected =
        java.util.Arrays.asList(
            null,
            "",
            "Bearer ",
            "Bearer wrong-token-of-sufficient-length-0123456789",
            "Bearer " + TEST_OPERATOR_TOKEN + "x",
            "Bearer " + TEST_OPERATOR_TOKEN.substring(1),
            "Basic " + TEST_OPERATOR_TOKEN,
            TEST_OPERATOR_TOKEN);
    for (String auth : rejected) {
      MockHttpServletResponse res = postRuns(auth, body);
      assertEquals(401, res.getStatus(), "Authorization: " + auth);
      assertEquals("Bearer", res.getHeader(HttpHeaders.WWW_AUTHENTICATE));
      assertFalse(res.getContentAsString().contains("uploadToken"));
    }
    // Unauthenticated garbage is 401 too (the token is checked before the body is parsed).
    assertEquals(401, postRaw(null, "{not json").getStatus());
    assertEquals(0, countRuns(runId));
    assertEquals(0L, jdbc.sql("SELECT count(*) FROM comparison_run WHERE repository_id = :r")
        .param("r", repositoryId).query(Long.class).single());
  }

  // ---- D3: trusted manifest and malformed values ----

  @Test
  void d3WrongManifestHashReturns422AndStoresNothing() throws Exception {
    String runId = UUID.randomUUID().toString();
    Map<String, Object> body = registration(runId, 1, 1, sha('1'));
    body.put("manifestSha256", sha256('0'));
    MockHttpServletResponse res = postRuns(OPERATOR, body);
    assertEquals(422, res.getStatus(), res.getContentAsString());
    assertTrue(res.getContentAsString().contains("manifestSha256"));
    assertEquals(0, countRuns(runId));
  }

  @Test
  void d3MalformedRegistrationsReturn400NamingTheFieldAndStoreNothing() throws Exception {
    String runId = UUID.randomUUID().toString();
    Map<String, Map.Entry<String, Object>> cases = new LinkedHashMap<>();
    cases.put("baseSha", Map.entry("baseSha", "ABC123"));
    cases.put("headSha", Map.entry("headSha", sha('f').toUpperCase()));
    cases.put("scannerRevision", Map.entry("scannerRevision", sha('e') + "0"));
    cases.put("configurationHash", Map.entry("configurationHash", "not-a-hash"));
    cases.put("runId", Map.entry("runId", runId.toUpperCase()));
    cases.put("attempt", Map.entry("attempt", 101));
    cases.put("pullRequestNumber", Map.entry("pullRequestNumber", 0));
    cases.put("repositoryId", Map.entry("repositoryId", "12"));
    cases.put("installationId", Map.entry("installationId", 0));
    cases.put("repositoryFullName", Map.entry("repositoryFullName", "no-slash"));
    cases.put("baseSelection", Map.entry("baseSelection", "LATEST"));
    for (Map.Entry<String, Map.Entry<String, Object>> c : cases.entrySet()) {
      Map<String, Object> body = registration(runId, 1, 1, sha('1'));
      body.put(c.getValue().getKey(), c.getValue().getValue());
      MockHttpServletResponse res = postRuns(OPERATOR, body);
      assertEquals(400, res.getStatus(), c.getKey() + " -> " + res.getContentAsString());
      String error = JSON.readTree(res.getContentAsByteArray()).get("error").textValue();
      assertTrue(error.startsWith(c.getKey() + ":"), c.getKey() + " -> " + error);
    }
    Map<String, Object> missing = registration(runId, 1, 1, sha('1'));
    missing.remove("headSha");
    assertEquals(400, postRuns(OPERATOR, missing).getStatus());
    assertEquals(400, postRaw(OPERATOR, "{not json").getStatus());
    assertEquals(400, postRaw(OPERATOR, "[]").getStatus());
    assertEquals(400, postRaw(OPERATOR, "").getStatus());
    assertEquals(0, countRuns(runId));
    assertEquals(0, countRuns(runId.toUpperCase()));
  }

  // ---- D4: idempotent re-registration and conflicts ----

  @Test
  void d4IdenticalReRegistrationKeepsTheRunAndRotatesTheToken() throws Exception {
    String runId = UUID.randomUUID().toString();
    Map<String, Object> body = registration(runId, 1, 3, sha('1'));
    MockHttpServletResponse first = postRuns(OPERATOR, body);
    assertEquals(201, first.getStatus());
    String token1 = token(first);
    Map<String, Object> before = runRow(runId, 1);

    MockHttpServletResponse second = postRuns(OPERATOR, body);
    assertEquals(200, second.getStatus(), second.getContentAsString());
    String token2 = token(second);
    assertNotEquals(token1, token2);

    Map<String, Object> after = runRow(runId, 1);
    assertEquals(1, countRuns(runId));
    assertEquals(before.get("id"), after.get("id"));
    assertEquals(before.get("created_at"), after.get("created_at"));
    assertEquals(TokenAuth.sha256Hex(token2), after.get("upload_token_sha256"));
    assertFalse(TokenAuth.matchesUploadToken("Bearer " + token1, (String) after.get("upload_token_sha256")));
    assertTrue(TokenAuth.matchesUploadToken("Bearer " + token2, (String) after.get("upload_token_sha256")));
  }

  @Test
  void d4ConflictingReRegistrationReturns409AndKeepsTheOriginal() throws Exception {
    String runId = UUID.randomUUID().toString();
    MockHttpServletResponse first = postRuns(OPERATOR, registration(runId, 1, 3, sha('1')));
    assertEquals(201, first.getStatus());
    Map<String, Object> original = runRow(runId, 1);

    MockHttpServletResponse otherHead = postRuns(OPERATOR, registration(runId, 1, 3, sha('2')));
    assertEquals(409, otherHead.getStatus(), otherHead.getContentAsString());
    assertFalse(otherHead.getContentAsString().contains("uploadToken"));

    MockHttpServletResponse otherPr = postRuns(OPERATOR, registration(runId, 1, 4, sha('1')));
    assertEquals(409, otherPr.getStatus(), otherPr.getContentAsString());

    Map<String, Object> otherScanner = registration(runId, 1, 3, sha('1'));
    otherScanner.put("scannerRevision", sha('f'));
    assertEquals(409, postRuns(OPERATOR, otherScanner).getStatus());

    assertEquals(1, countRuns(runId));
    assertEquals(original, runRow(runId, 1));
    assertEquals(TokenAuth.sha256Hex(token(first)), runRow(runId, 1).get("upload_token_sha256"));
  }

  // ---- D14: supersession ----

  @Test
  void d14NewRunForThePullRequestSupersedesOlderRunsAndTheirPendingOutboxRows() throws Exception {
    int pr = 11;
    String runA = UUID.randomUUID().toString();
    String runC = UUID.randomUUID().toString();
    String otherPrRun = UUID.randomUUID().toString();
    assertEquals(201, postRuns(OPERATOR, registration(runC, 1, pr, sha('3'))).getStatus());
    assertEquals(201, postRuns(OPERATOR, registration(runA, 1, pr, sha('1'))).getStatus());
    assertEquals(201, postRuns(OPERATOR, registration(otherPrRun, 1, pr + 1, sha('4'))).getStatus());
    // C was superseded by A at registration; A and the other PR's run are current.
    assertNotNull(runRow(runC, 1).get("superseded_at"));
    assertNull(runRow(runA, 1).get("superseded_at"));

    tx.executeWithoutResult(s -> {
      queue.enqueue(command(runA, 1, pr, sha('1')));
      queue.enqueue(command(runC, 1, pr, sha('3')));
      queue.enqueue(command(otherPrRun, 1, pr + 1, sha('4')));
    });
    jdbc.sql("UPDATE check_publication SET state = 'PUBLISHED', check_run_id = 99 WHERE external_id = :e")
        .param("e", PublishCheckCommand.externalIdFor(runC, 1))
        .update();

    // A new attempt of run A is a new Comparison_Run for the same pull request.
    MockHttpServletResponse res = postRuns(OPERATOR, registration(runA, 2, pr, sha('5')));
    assertEquals(201, res.getStatus(), res.getContentAsString());

    assertNotNull(runRow(runA, 1).get("superseded_at"));
    assertNull(runRow(runA, 2).get("superseded_at"));
    assertNotNull(runRow(runC, 1).get("superseded_at"));
    assertNull(runRow(otherPrRun, 1).get("superseded_at"));
    assertEquals("SUPERSEDED", publicationState(runA, 1));
    assertEquals("PUBLISHED", publicationState(runC, 1), "a published Check is history, not rewritten");
    assertEquals("PENDING", publicationState(otherPrRun, 1), "another pull request is untouched");

    // Identical re-registration of the superseded run rotates its token but changes no supersession.
    assertEquals(200, postRuns(OPERATOR, registration(runA, 1, pr, sha('1'))).getStatus());
    assertNotNull(runRow(runA, 1).get("superseded_at"));
    assertNull(runRow(runA, 2).get("superseded_at"));

    // History is preserved: nothing was deleted.
    assertEquals(3L, jdbc.sql("SELECT count(*) FROM comparison_run WHERE repository_id = :r AND pull_request_number = :p")
        .param("r", repositoryId).param("p", pr).query(Long.class).single());
    assertEquals(3L, jdbc.sql("SELECT count(*) FROM check_publication WHERE repository_id = :r")
        .param("r", repositoryId).query(Long.class).single());
  }

  // ---- helpers ----

  private Map<String, Object> registration(String runId, int attempt, int pr, String headSha) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("repositoryId", repositoryId);
    m.put("repositoryFullName", "octo-org/web-app");
    m.put("installationId", 4242);
    m.put("pullRequestNumber", pr);
    m.put("runId", runId);
    m.put("attempt", attempt);
    m.put("baseSelection", "MERGE_BASE");
    m.put("baseSha", sha('a'));
    m.put("headSha", headSha);
    m.put("manifestSha256", TRUSTED_MANIFEST_SHA256);
    m.put("configurationHash", sha256('c'));
    m.put("scannerRevision", sha('e'));
    return m;
  }

  private PublishCheckCommand command(String runId, int attempt, int pr, String headSha) {
    return new PublishCheckCommand(
        PublishCheckCommand.externalIdFor(runId, attempt), repositoryId, "octo-org/web-app", 4242, pr, headSha,
        PublishCheckCommand.CHECK_NAME, "completed", "failure", "title", "summary");
  }

  private MockHttpServletResponse postRuns(String authorization, Map<String, Object> body) throws Exception {
    return postRaw(authorization, JSON.writeValueAsString(body));
  }

  private MockHttpServletResponse postRaw(String authorization, String body) throws Exception {
    var req = post("/api/v1/runs").contentType(MediaType.APPLICATION_JSON).content(body);
    if (authorization != null) req.header(HttpHeaders.AUTHORIZATION, authorization);
    return mvc.perform(req).andReturn().getResponse();
  }

  private static String token(MockHttpServletResponse res) throws Exception {
    return JSON.readTree(res.getContentAsByteArray()).get("uploadToken").textValue();
  }

  private Map<String, Object> runRow(String runId, int attempt) {
    return jdbc.sql("SELECT * FROM comparison_run WHERE run_id = CAST(:id AS uuid) AND attempt = :a")
        .param("id", runId).param("a", attempt).query().singleRow();
  }

  private int countRuns(String runId) {
    return jdbc.sql("SELECT count(*) FROM comparison_run WHERE run_id::text = :id")
        .param("id", runId).query(Integer.class).single();
  }

  private String publicationState(String runId, int attempt) {
    return jdbc.sql("SELECT state FROM check_publication WHERE external_id = :e")
        .param("e", PublishCheckCommand.externalIdFor(runId, attempt)).query(String.class).single();
  }

  private static String sha(char c) {
    return String.valueOf(c).repeat(40);
  }

  private static String sha256(char c) {
    return String.valueOf(c).repeat(64);
  }
}
