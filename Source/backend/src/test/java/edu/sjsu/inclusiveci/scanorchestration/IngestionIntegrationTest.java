package edu.sjsu.inclusiveci.scanorchestration;

import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.R0;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.R1;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.R2;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.RUN_A;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.RUN_B;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.EvaluatedComparison;
import edu.sjsu.inclusiveci.findingevaluation.FindingEvaluation;
import edu.sjsu.inclusiveci.findingevaluation.RegisteredComparison;
import edu.sjsu.inclusiveci.findingevaluation.TrustedContracts;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.SideDocuments;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;

/**
 * D5 to D9, D12, D13 and supersession: evidence ingestion through MockMvc with the real T14
 * documents against the real PostgreSQL test database (Req 4.1 to 4.7, 4.9, 4.10, 7.2).
 */
class IngestionIntegrationTest extends IngestionMvcTestBase {

  @Autowired TrustedContracts contracts;

  private EvaluatedComparison facade(Map<String, Object> registration, String baseDir, String headDir) {
    RegisteredComparison run =
        new RegisteredComparison(
            T14Runs.REPOSITORY_ID, T14Runs.PULL_REQUEST, (String) registration.get("runId"), T14Runs.ATTEMPT,
            "MERGE_BASE", (String) registration.get("baseSha"), (String) registration.get("headSha"),
            T14Runs.MANIFEST_SHA256, T14Runs.CONFIGURATION_HASH, (String) registration.get("scannerRevision"));
    SideDocuments base = T14Runs.side(baseDir);
    SideDocuments head = T14Runs.side(headDir);
    return new FindingEvaluation(contracts).evaluate(run, base.result(), base.provenance(), head.result(), head.provenance());
  }

  /** The stored evaluation and outbox row equal the facade's output for the registered run. */
  private void assertStoredEvaluation(String runId, String headSha, EvaluatedComparison expected) {
    assertEquals(1, T14Runs.evaluationCount(jdbc, runId, 1));
    assertEquals(1, T14Runs.outboxCount(jdbc, runId, 1));
    Map<String, Object> e = T14Runs.evaluationRow(jdbc, runId, 1);
    assertEquals(expected.comparisonStatus(), e.get("comparison_status"));
    assertEquals(expected.outcome(), e.get("outcome"));
    assertArrayEquals(expected.comparisonJson(), (byte[]) e.get("comparison_json"));
    assertArrayEquals(expected.decisionJson(), (byte[]) e.get("decision_json"));
    Map<String, Object> o = T14Runs.outboxRow(jdbc, runId, 1);
    assertEquals("inclusiveci:" + runId + ":1", o.get("external_id"));
    assertEquals(T14Runs.REPOSITORY_ID, o.get("repository_id"));
    assertEquals(T14Runs.FULL_NAME, o.get("repository_full_name"));
    assertEquals(T14Runs.INSTALLATION_ID, o.get("installation_id"));
    assertEquals(T14Runs.PULL_REQUEST, o.get("pull_request_number"));
    assertEquals(headSha, o.get("head_sha"));
    assertEquals("InclusiveCI accessibility", o.get("check_name"));
    assertEquals("completed", o.get("check_status"));
    assertEquals(expected.checkConclusion(), o.get("conclusion"));
    assertEquals(expected.checkTitle(), o.get("title"));
    assertEquals(expected.checkSummary(), o.get("summary"));
    assertEquals("PENDING", o.get("state"));
    assertEquals(0, o.get("attempts"));
    assertNull(o.get("check_run_id"));
  }

  private void assertSideStored(String runId, String side, SideDocuments docs) {
    Map<String, Object> row = T14Runs.sideRow(jdbc, runId, 1, side);
    assertArrayEquals(docs.result(), (byte[]) row.get("scan_result"));
    assertArrayEquals(docs.provenance(), (byte[]) row.get("provenance"));
    assertEquals(IngestionService.sha256Hex(docs.result()), row.get("scan_result_sha256"));
    assertEquals(IngestionService.sha256Hex(docs.provenance()), row.get("provenance_sha256"));
  }

  // ---- D5 / D6: arrival order ----

  @Test
  void d5BaseThenHeadStoresBothSidesEvaluatesRunAAsBlockAndEnqueuesOneFailureCheck() throws Exception {
    String token = register(T14Runs.runA());
    MockHttpServletResponse base = upload(RUN_A, 1, "BASE", token, T14Runs.side("A-base"));
    assertEquals(201, base.getStatus(), base.getContentAsString());
    assertFalse(json(base).get("evaluated").booleanValue());
    assertEquals(0, T14Runs.evaluationCount(jdbc, RUN_A, 1));
    assertEquals(0, T14Runs.outboxCount(jdbc, RUN_A, 1));

    MockHttpServletResponse head = upload(RUN_A, 1, "HEAD", token, T14Runs.side("A-head"));
    assertEquals(201, head.getStatus(), head.getContentAsString());
    assertTrue(json(head).get("evaluated").booleanValue());
    assertEquals("BLOCK", json(head).get("outcome").textValue());

    assertSideStored(RUN_A, "BASE", T14Runs.side("A-base"));
    assertSideStored(RUN_A, "HEAD", T14Runs.side("A-head"));
    EvaluatedComparison expected = facade(T14Runs.runA(), "A-base", "A-head");
    assertEquals("COMPARABLE_COMPLETE", expected.comparisonStatus());
    assertEquals("BLOCK", expected.outcome());
    assertEquals("failure", expected.checkConclusion());
    assertStoredEvaluation(RUN_A, R1, expected);
    assertTrue(new String((byte[]) T14Runs.evaluationRow(jdbc, RUN_A, 1).get("decision_json"), StandardCharsets.UTF_8)
        .contains("\"headSha\":\"" + R1 + "\""));
  }

  @Test
  void d6HeadThenBaseProducesTheSameEvaluationBytesAsBaseThenHead() throws Exception {
    String token = register(T14Runs.runA());
    MockHttpServletResponse head = upload(RUN_A, 1, "HEAD", token, T14Runs.side("A-head"));
    assertEquals(201, head.getStatus(), head.getContentAsString());
    assertFalse(json(head).get("evaluated").booleanValue());
    assertEquals(0, T14Runs.evaluationCount(jdbc, RUN_A, 1));

    MockHttpServletResponse base = upload(RUN_A, 1, "BASE", token, T14Runs.side("A-base"));
    assertEquals(201, base.getStatus(), base.getContentAsString());
    assertEquals("BLOCK", json(base).get("outcome").textValue());
    assertSideStored(RUN_A, "BASE", T14Runs.side("A-base"));
    assertSideStored(RUN_A, "HEAD", T14Runs.side("A-head"));
    assertStoredEvaluation(RUN_A, R1, facade(T14Runs.runA(), "A-base", "A-head"));
  }

  // ---- D7 / D8: repeats ----

  @Test
  void d7IdenticalRepeatUploadsReturn200AndChangeNothing() throws Exception {
    String token = register(T14Runs.runA());
    assertEquals(201, upload(RUN_A, 1, "BASE", token, T14Runs.side("A-base")).getStatus());
    Map<String, Object> baseBefore = T14Runs.sideRow(jdbc, RUN_A, 1, "BASE");

    MockHttpServletResponse repeat = upload(RUN_A, 1, "BASE", token, T14Runs.side("A-base"));
    assertEquals(200, repeat.getStatus(), repeat.getContentAsString());
    assertEquals("identical", json(repeat).get("result").textValue());
    assertEquals(1, T14Runs.sideCount(jdbc, RUN_A, 1));
    assertEquals(0, T14Runs.evaluationCount(jdbc, RUN_A, 1));

    assertEquals(201, upload(RUN_A, 1, "HEAD", token, T14Runs.side("A-head")).getStatus());
    Map<String, Object> evaluationBefore = T14Runs.evaluationRow(jdbc, RUN_A, 1);
    Map<String, Object> outboxBefore = T14Runs.outboxRow(jdbc, RUN_A, 1);

    for (String side : List.of("BASE", "HEAD", "BASE")) {
      MockHttpServletResponse again =
          upload(RUN_A, 1, side, token, T14Runs.side(side.equals("BASE") ? "A-base" : "A-head"));
      assertEquals(200, again.getStatus(), again.getContentAsString());
      assertFalse(json(again).get("evaluated").booleanValue());
    }
    assertEquals(2, T14Runs.sideCount(jdbc, RUN_A, 1));
    assertEquals(1, T14Runs.evaluationCount(jdbc, RUN_A, 1));
    assertEquals(1, T14Runs.outboxCount(jdbc, RUN_A, 1));
    assertEquals(2, T14Runs.totalRows(jdbc, "side_upload"));
    assertEquals(1, T14Runs.totalRows(jdbc, "evaluation"));
    assertEquals(1, T14Runs.totalRows(jdbc, "check_publication"));
    assertRowEquals(baseBefore, T14Runs.sideRow(jdbc, RUN_A, 1, "BASE"));
    assertRowEquals(evaluationBefore, T14Runs.evaluationRow(jdbc, RUN_A, 1));
    assertEquals(outboxBefore, T14Runs.outboxRow(jdbc, RUN_A, 1));
  }

  @Test
  void d8ConflictingRepeatUploadReturns409AndKeepsTheOriginalBytes() throws Exception {
    String token = register(T14Runs.runA());
    SideDocuments aBase = T14Runs.side("A-base");
    SideDocuments aHead = T14Runs.side("A-head");
    assertEquals(201, upload(RUN_A, 1, "BASE", token, aBase).getStatus());
    Map<String, Object> before = T14Runs.sideRow(jdbc, RUN_A, 1, "BASE");

    // Different scan result, different provenance, and both different (the real HEAD documents).
    List<MockHttpServletResponse> conflicts =
        List.of(
            upload(RUN_A, 1, "BASE", token, aHead.result(), aBase.provenance()),
            upload(RUN_A, 1, "BASE", token, aBase.result(), aHead.provenance()),
            upload(RUN_A, 1, "BASE", token, aHead));
    for (MockHttpServletResponse res : conflicts) {
      assertEquals(409, res.getStatus(), res.getContentAsString());
    }
    assertEquals(1, T14Runs.sideCount(jdbc, RUN_A, 1));
    assertRowEquals(before, T14Runs.sideRow(jdbc, RUN_A, 1, "BASE"));
    assertSideStored(RUN_A, "BASE", aBase);
    assertEquals(0, T14Runs.evaluationCount(jdbc, RUN_A, 1));
    assertEquals(0, T14Runs.outboxCount(jdbc, RUN_A, 1));

    // After evaluation the stored sides stay immutable too.
    assertEquals(201, upload(RUN_A, 1, "HEAD", token, aHead).getStatus());
    Map<String, Object> evaluation = T14Runs.evaluationRow(jdbc, RUN_A, 1);
    assertEquals(409, upload(RUN_A, 1, "HEAD", token, aBase).getStatus());
    assertSideStored(RUN_A, "HEAD", aHead);
    assertRowEquals(evaluation, T14Runs.evaluationRow(jdbc, RUN_A, 1));
    assertEquals(1, T14Runs.outboxCount(jdbc, RUN_A, 1));
  }

  // ---- D9: concurrency ----

  @Test
  void d9EightConcurrentUploadersCreateExactlyOneEvaluationAndOneOutboxRowInEachOfTenRounds() throws Exception {
    SideDocuments aBase = T14Runs.side("A-base");
    SideDocuments aHead = T14Runs.side("A-head");
    EvaluatedComparison expected = facade(T14Runs.runA(), "A-base", "A-head");
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      for (int round = 0; round < 10; round++) {
        if (round > 0) freshSchemaAndMockMvc();
        String token = register(T14Runs.runA());
        CountDownLatch start = new CountDownLatch(1);
        List<Future<int[]>> futures = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
          String side = t % 2 == 0 ? "BASE" : "HEAD";
          SideDocuments docs = side.equals("BASE") ? aBase : aHead;
          futures.add(pool.submit(() -> {
            start.await();
            MockHttpServletResponse res = upload(RUN_A, 1, side, token, docs);
            boolean evaluated = res.getStatus() < 300 && json(res).get("evaluated").booleanValue();
            return new int[] {side.equals("BASE") ? 0 : 1, res.getStatus(), evaluated ? 1 : 0};
          }));
        }
        start.countDown();
        int[][] created = new int[2][1];
        int[][] identical = new int[2][1];
        int evaluatedResponses = 0;
        for (Future<int[]> f : futures) {
          int[] r = f.get(60, TimeUnit.SECONDS);
          assertTrue(r[1] == 200 || r[1] == 201, "round " + round + ": status " + r[1]);
          if (r[1] == 201) created[r[0]][0]++;
          else identical[r[0]][0]++;
          evaluatedResponses += r[2];
        }
        String msg = "round " + round;
        assertEquals(1, created[0][0], msg + " BASE 201s");
        assertEquals(1, created[1][0], msg + " HEAD 201s");
        assertEquals(3, identical[0][0], msg + " BASE 200s");
        assertEquals(3, identical[1][0], msg + " HEAD 200s");
        assertEquals(1, evaluatedResponses, msg + " responses that created the evaluation");
        assertEquals(2, T14Runs.totalRows(jdbc, "side_upload"), msg);
        assertEquals(1, T14Runs.totalRows(jdbc, "evaluation"), msg);
        assertEquals(1, T14Runs.totalRows(jdbc, "check_publication"), msg);
        assertStoredEvaluation(RUN_A, R1, expected);
      }
    } finally {
      pool.shutdownNow();
    }
  }

  // ---- D12: authentication and bounds ----

  @Test
  void d12WrongTokenOtherRunsTokenAndUnknownRunAreIndistinguishable401s() throws Exception {
    String tokenA = register(T14Runs.runA());
    String otherRun = UUID.randomUUID().toString();
    Map<String, Object> other = T14Runs.registration(otherRun, R0, R2);
    other.put("repositoryId", 987654321L);
    String tokenOther = register(other);
    SideDocuments aBase = T14Runs.side("A-base");

    MockHttpServletResponse reference = upload(RUN_A, 1, "BASE", "wrong-token", aBase);
    assertEquals(401, reference.getStatus());
    assertEquals("Bearer", reference.getHeader(HttpHeaders.WWW_AUTHENTICATE));
    String body = reference.getContentAsString();

    List<MockHttpServletResponse> rejected = new ArrayList<>();
    rejected.add(upload(RUN_A, 1, "BASE", null, aBase));                       // no token
    rejected.add(upload(RUN_A, 1, "BASE", tokenOther, aBase));                 // other run's token
    rejected.add(upload(RUN_A, 1, "BASE", tokenA + "x", aBase));               // near miss
    rejected.add(upload(UUID.randomUUID().toString(), 1, "BASE", tokenA, aBase)); // unknown run
    rejected.add(upload(RUN_A, 2, "BASE", tokenA, aBase));                     // unregistered attempt
    rejected.add(upload(RUN_A.toUpperCase(), 1, "BASE", tokenA, aBase));       // non-canonical run ID
    rejected.add(upload("not-a-uuid", 1, "BASE", tokenA, aBase));
    rejected.add(upload(RUN_A, "abc", "BASE", tokenA, aBase));
    rejected.add(upload(RUN_A, 101, "BASE", tokenA, aBase));
    rejected.add(upload(RUN_A, 1, "MIDDLE", "wrong-token", aBase));            // auth before validation
    rejected.add(upload(RUN_A, 1, "BASE", "wrong-token", new byte[(int) UploadController.MAX_PART_BYTES + 1], null));
    for (MockHttpServletResponse res : rejected) {
      assertEquals(401, res.getStatus());
      assertEquals("Bearer", res.getHeader(HttpHeaders.WWW_AUTHENTICATE));
      assertEquals(body, res.getContentAsString());
    }
    assertEquals(0, T14Runs.totalRows(jdbc, "side_upload"));
    // Only one token per run works, and the run's own token still does.
    assertEquals(201, upload(otherRun, 1, "BASE", tokenOther, aBase).getStatus());
    assertEquals(201, upload(RUN_A, 1, "BASE", tokenA, aBase).getStatus());
  }

  @Test
  void d12OversizeMissingEmptyOrMalformedPartsAreRejectedWithoutStoringAnything() throws Exception {
    String token = register(T14Runs.runA());
    SideDocuments aBase = T14Runs.side("A-base");
    byte[] oversize = new byte[(int) UploadController.MAX_PART_BYTES + 1];
    Arrays.fill(oversize, (byte) ' ');

    assertEquals(413, upload(RUN_A, 1, "BASE", token, oversize, aBase.provenance()).getStatus());
    assertEquals(413, upload(RUN_A, 1, "BASE", token, aBase.result(), oversize).getStatus());
    assertEquals(400, upload(RUN_A, 1, "BASE", token, aBase.result(), null).getStatus());
    assertEquals(400, upload(RUN_A, 1, "BASE", token, null, aBase.provenance()).getStatus());
    assertEquals(400, upload(RUN_A, 1, "BASE", token, new byte[0], aBase.provenance()).getStatus());
    assertEquals(400, upload(RUN_A, 1, "base", token, aBase).getStatus());
    assertEquals(400, upload(RUN_A, 1, "MIDDLE", token, aBase).getStatus());
    MockHttpServletResponse twoScans =
        mvc.perform(uploadRequest(RUN_A, 1, "BASE", token)
                .file(scanResultPart(aBase.result()))
                .file(scanResultPart(aBase.result()))
                .file(provenancePart(aBase.provenance())))
            .andReturn().getResponse();
    assertEquals(400, twoScans.getStatus());
    MockHttpServletResponse notMultipart =
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/api/v1/runs/{r}/attempts/1/sides/BASE", RUN_A)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(aBase.result()))
            .andReturn().getResponse();
    assertEquals(400, notMultipart.getStatus());
    assertEquals(0, T14Runs.totalRows(jdbc, "side_upload"));

    // The bound is inclusive: a 1 MiB part is accepted (and stored byte for byte).
    byte[] exactlyOneMiB = new byte[(int) UploadController.MAX_PART_BYTES];
    Arrays.fill(exactlyOneMiB, (byte) ' ');
    assertEquals(201, upload(RUN_A, 1, "BASE", token, exactlyOneMiB, aBase.provenance()).getStatus());
    assertArrayEquals(exactlyOneMiB, (byte[]) T14Runs.sideRow(jdbc, RUN_A, 1, "BASE").get("scan_result"));
  }

  // ---- D13: inconclusive and incompatible evidence still yields an evaluation ----

  @Test
  void d13RealRunBIsInconclusiveWithAFailureCheck() throws Exception {
    String token = register(T14Runs.runB());
    assertEquals(201, upload(RUN_B, 1, "BASE", token, T14Runs.side("B-base")).getStatus());
    MockHttpServletResponse head = upload(RUN_B, 1, "HEAD", token, T14Runs.side("B-head"));
    assertEquals(201, head.getStatus(), head.getContentAsString());
    assertEquals("INCONCLUSIVE", json(head).get("outcome").textValue());
    EvaluatedComparison expected = facade(T14Runs.runB(), "B-base", "B-head");
    assertEquals("COMPARABLE_INCOMPLETE", expected.comparisonStatus());
    assertEquals("failure", expected.checkConclusion());
    assertStoredEvaluation(RUN_B, R2, expected);
  }

  @Test
  void d13MixedRunEvidenceIsIncompatibleWithAFailureCheck() throws Exception {
    String token = register(T14Runs.runA());
    assertEquals(201, upload(RUN_A, 1, "BASE", token, T14Runs.side("A-base")).getStatus());
    MockHttpServletResponse head = upload(RUN_A, 1, "HEAD", token, T14Runs.side("B-head"));
    assertEquals(201, head.getStatus(), head.getContentAsString());
    assertEquals("INCONCLUSIVE", json(head).get("outcome").textValue());
    EvaluatedComparison expected = facade(T14Runs.runA(), "A-base", "B-head");
    assertEquals("INCOMPATIBLE", expected.comparisonStatus());
    assertEquals("failure", expected.checkConclusion());
    assertStoredEvaluation(RUN_A, R1, expected);
  }

  @Test
  void d13UploadedDocumentsNeverRedefineTheRegisteredIdentity() throws Exception {
    // Registered HEAD is R2, but the real run A documents say R1: the registration wins.
    Map<String, Object> registered = T14Runs.registration(RUN_A, R0, R2);
    String token = register(registered);
    SideDocuments aBase = T14Runs.side("A-base");
    SideDocuments aHead = T14Runs.side("A-head");
    // A client-supplied identity in extra parts is ignored.
    byte[] clientExpected =
        JSON.writeValueAsBytes(Map.of("runId", RUN_A, "headSha", R1, "baseSha", R0, "repositoryId", 1));
    MockMultipartFile expectedPart =
        new MockMultipartFile("expectedComparison", "expected.json", MediaType.APPLICATION_JSON_VALUE, clientExpected);
    assertEquals(201, mvc.perform(uploadRequest(RUN_A, 1, "BASE", token)
            .file(scanResultPart(aBase.result())).file(provenancePart(aBase.provenance())).file(expectedPart))
        .andReturn().getResponse().getStatus());
    MockHttpServletResponse head =
        mvc.perform(uploadRequest(RUN_A, 1, "HEAD", token)
                .file(scanResultPart(aHead.result())).file(provenancePart(aHead.provenance())).file(expectedPart)
                .param("headSha", R1))
            .andReturn().getResponse();
    assertEquals(201, head.getStatus(), head.getContentAsString());
    assertEquals("INCONCLUSIVE", json(head).get("outcome").textValue());
    EvaluatedComparison expected = facade(registered, "A-base", "A-head");
    assertEquals("INCOMPATIBLE", expected.comparisonStatus());
    assertStoredEvaluation(RUN_A, R2, expected);
  }

  // ---- supersession: history is kept, a superseded run's Check is never published ----

  @Test
  void supersededRunStillStoresItsEvaluationButItsOutboxRowIsSuperseded() throws Exception {
    String tokenA = register(T14Runs.runA());
    String tokenB = register(T14Runs.runB()); // same repository and pull request: A is superseded
    assertEquals(201, upload(RUN_A, 1, "HEAD", tokenA, T14Runs.side("A-head")).getStatus());
    assertEquals(201, upload(RUN_B, 1, "BASE", tokenB, T14Runs.side("B-base")).getStatus());
    MockHttpServletResponse a = upload(RUN_A, 1, "BASE", tokenA, T14Runs.side("A-base"));
    assertEquals(201, a.getStatus(), a.getContentAsString());
    assertEquals("BLOCK", json(a).get("outcome").textValue());
    assertEquals(1, T14Runs.evaluationCount(jdbc, RUN_A, 1));
    assertEquals("SUPERSEDED", T14Runs.outboxRow(jdbc, RUN_A, 1).get("state"));

    MockHttpServletResponse b = upload(RUN_B, 1, "HEAD", tokenB, T14Runs.side("B-head"));
    assertEquals(201, b.getStatus(), b.getContentAsString());
    assertEquals("PENDING", T14Runs.outboxRow(jdbc, RUN_B, 1).get("state"));
    assertEquals("SUPERSEDED", T14Runs.outboxRow(jdbc, RUN_A, 1).get("state"));
    assertEquals(4, T14Runs.totalRows(jdbc, "side_upload"));
    assertEquals(2, T14Runs.totalRows(jdbc, "evaluation"));
    assertEquals(2, T14Runs.totalRows(jdbc, "check_publication"));
  }

  /** Row equality with byte arrays compared by content. */
  private static void assertRowEquals(Map<String, Object> expected, Map<String, Object> actual) {
    assertEquals(expected.keySet(), actual.keySet());
    for (String k : expected.keySet()) {
      Object e = expected.get(k);
      Object a = actual.get(k);
      if (e instanceof byte[] eb) assertArrayEquals(eb, (byte[]) a, k);
      else assertEquals(e, a, k);
    }
  }
}
