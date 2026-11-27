package edu.sjsu.inclusiveci.githubintegration;

import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.R0;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.R1;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.R2;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.RUN_A;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.RUN_B;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.SCANNER_REVISION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.sjsu.inclusiveci.DatabaseSpringTest;
import edu.sjsu.inclusiveci.DatabaseTestSupport;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.SideDocuments;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/**
 * P11: conclusions and commit SHA from real evaluations. The real T14 evidence is registered,
 * uploaded through the HTTP API and evaluated; the publisher then sends what the outbox holds to a
 * fake GitHub (Req 5.9). PASS → success is the {@code CheckPresenter} mapping (policy test PT15);
 * here a {@code success} row is checked to be forwarded unchanged.
 */
class CheckPublisherEndToEndTest extends DatabaseSpringTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String MANIFEST_SHA256 = "80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac";
  private static final String CONFIGURATION_HASH = "a625d0150f4e5c9e2e7f974d0a7ea4156b9f044ef9d0c578bab837c307e9b3fd";

  @Autowired WebApplicationContext context;
  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactionManager;
  @Autowired TransactionTemplate tx;
  @Autowired CheckPublicationQueue queue;

  private MockMvc mvc;
  private FakeGitHubClient github;
  private CheckPublisher publisher;

  @BeforeEach
  void freshSchema() {
    DatabaseTestSupport.cleanAndMigrate(); // the T14 documents carry a fixed run identity
    mvc = MockMvcBuilders.webAppContextSetup(context).build();
    github = new FakeGitHubClient();
    publisher = new CheckPublisher(jdbc, transactionManager, github);
  }

  @Test
  void p11_blockAndInconclusiveRunsPublishFailureOnTheRegisteredHeadSha() throws Exception {
    evaluate(RUN_A, R0, R1, "A");
    assertEquals(1, publisher.runOnce(due()));
    CheckRunPayload a = github.calls().get(0).payload();
    assertEquals("CREATE", github.calls().get(0).action());
    assertEquals(R1, a.headSha()); // the registered HEAD, never the base R0
    assertEquals("inclusiveci:" + RUN_A + ":1", a.externalId());
    assertEquals("completed", a.status());
    assertEquals("failure", a.conclusion()); // BLOCK
    assertEquals("octo-org/web-app", a.repositoryFullName());
    assertEquals(4242L, a.installationId());
    assertEquals("InclusiveCI accessibility", a.checkName());

    // Run B is a newer run of the same pull request; run A is already PUBLISHED and stays so.
    evaluate(RUN_B, R1, R2, "B");
    assertEquals("BLOCK", outcome(RUN_A));
    assertEquals("INCONCLUSIVE", outcome(RUN_B));
    assertEquals(1, publisher.runOnce(due()));
    CheckRunPayload b = github.calls().get(1).payload();
    assertEquals(R2, b.headSha());
    assertEquals("failure", b.conclusion()); // INCONCLUSIVE
    assertEquals("inclusiveci:" + RUN_B + ":1", b.externalId());
    assertEquals(List.of("CREATE", "CREATE"), github.actions());
    assertEquals("PUBLISHED", state(RUN_A));
    assertEquals("PUBLISHED", state(RUN_B));
  }

  @Test
  void p11_successConclusionIsForwardedUnchanged() {
    String externalId = PublishCheckCommand.externalIdFor(UUID.randomUUID().toString(), 1);
    String head = "c".repeat(40);
    tx.executeWithoutResult(s -> queue.enqueue(new PublishCheckCommand(externalId, 9, "octo-org/web-app", 77, 3,
        head, PublishCheckCommand.CHECK_NAME, "completed", "success", "No new barriers", "PASS summary")));
    publisher.runOnce(due());
    CheckRunPayload p = github.calls().get(0).payload();
    assertEquals("success", p.conclusion());
    assertEquals(head, p.headSha());
  }

  private void evaluate(String runId, String baseSha, String headSha, String run) throws Exception {
    Map<String, Object> r = new LinkedHashMap<>();
    r.put("repositoryId", 1L);
    r.put("repositoryFullName", "octo-org/web-app");
    r.put("installationId", 4242L);
    r.put("pullRequestNumber", 1);
    r.put("runId", runId);
    r.put("attempt", 1);
    r.put("baseSelection", "MERGE_BASE");
    r.put("baseSha", baseSha);
    r.put("headSha", headSha);
    r.put("manifestSha256", MANIFEST_SHA256);
    r.put("configurationHash", CONFIGURATION_HASH);
    r.put("scannerRevision", SCANNER_REVISION);
    MockHttpServletResponse res = mvc.perform(post("/api/v1/runs")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + TEST_OPERATOR_TOKEN)
            .contentType(MediaType.APPLICATION_JSON)
            .content(JSON.writeValueAsString(r)))
        .andReturn().getResponse();
    assertEquals(201, res.getStatus());
    String token = JSON.readTree(res.getContentAsByteArray()).get("uploadToken").textValue();
    assertEquals(201, upload(runId, "BASE", token, JsonComparisonRealEvidenceT14Test.side(run + "-base")));
    assertEquals(201, upload(runId, "HEAD", token, JsonComparisonRealEvidenceT14Test.side(run + "-head")));
  }

  private int upload(String runId, String side, String token, SideDocuments docs) throws Exception {
    return mvc.perform(multipart(HttpMethod.PUT, "/api/v1/runs/{runId}/attempts/{attempt}/sides/{side}", runId, 1, side)
            .file(new MockMultipartFile("scanResult", "scan-result.json", MediaType.APPLICATION_JSON_VALUE, docs.result()))
            .file(new MockMultipartFile("provenance", "provenance.json", MediaType.APPLICATION_JSON_VALUE, docs.provenance()))
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andReturn().getResponse().getStatus();
  }

  private String outcome(String runId) {
    return jdbc.sql("SELECT e.outcome FROM evaluation e JOIN comparison_run r ON r.id = e.run_pk "
            + "WHERE r.run_id = CAST(:id AS uuid)")
        .param("id", runId).query(String.class).single();
  }

  private String state(String runId) {
    return jdbc.sql("SELECT state FROM check_publication WHERE external_id = :e")
        .param("e", "inclusiveci:" + runId + ":1").query(String.class).single();
  }

  private static Instant due() {
    return Instant.now().plusSeconds(1);
  }
}
