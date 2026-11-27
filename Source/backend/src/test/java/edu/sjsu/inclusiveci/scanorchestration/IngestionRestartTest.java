package edu.sjsu.inclusiveci.scanorchestration;

import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.R1;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.RUN_A;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.sjsu.inclusiveci.DatabaseSpringTest;
import edu.sjsu.inclusiveci.DatabaseTestSupport;
import edu.sjsu.inclusiveci.InclusiveCiApplication;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.SideDocuments;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * D11: restart persistence (Req 4.2, 4.6, 7.2). Each phase starts a separate, complete application
 * (embedded Tomcat on a random 127.0.0.1 port, the app role, Flyway as the migrator) on the real
 * PostgreSQL test database, talks to it over real HTTP, and shuts it down before the next phase.
 */
class IngestionRestartTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  @BeforeAll
  static void freshSchema() {
    DatabaseTestSupport.cleanAndMigrate();
  }

  /** A new application context; command-line arguments outrank application.yaml, so only the test database is used. */
  private static ConfigurableApplicationContext start() {
    ConfigurableApplicationContext ctx =
        new SpringApplicationBuilder(InclusiveCiApplication.class)
            .run(
                "--spring.datasource.url=" + DatabaseTestSupport.testJdbcUrl(),
                "--inclusiveci.contracts-dir=" + System.getProperty("inclusiveci.contractsDir"),
                "--inclusiveci.operator-token=" + DatabaseSpringTest.TEST_OPERATOR_TOKEN,
                "--server.port=0",
                // shares the app role's 20-connection limit with the cached test contexts
                "--spring.datasource.hikari.maximum-pool-size=4",
                "--spring.datasource.hikari.minimum-idle=1");
    JdbcClient jdbc = ctx.getBean(JdbcClient.class);
    assertEquals(DatabaseTestSupport.testDatabaseName(),
        jdbc.sql("SELECT current_database()").query(String.class).single());
    return ctx;
  }

  private static String baseUrl(ConfigurableApplicationContext ctx) {
    String port = ctx.getEnvironment().getProperty("local.server.port");
    assertNotNull(port, "local.server.port");
    return "http://127.0.0.1:" + port;
  }

  private static HttpResponse<byte[]> register(String baseUrl, Map<String, Object> body) throws Exception {
    HttpRequest req =
        HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/runs"))
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", "Bearer " + DatabaseSpringTest.TEST_OPERATOR_TOKEN)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)))
            .build();
    return HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray());
  }

  private static HttpResponse<byte[]> upload(String baseUrl, String side, String token, SideDocuments docs)
      throws Exception {
    String boundary = "inclusiveci-" + UUID.randomUUID();
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    writePart(body, boundary, "scanResult", "scan-result.json", docs.result());
    writePart(body, boundary, "provenance", "provenance.json", docs.provenance());
    body.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
    HttpRequest req =
        HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/runs/" + RUN_A + "/attempts/1/sides/" + side))
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "multipart/form-data; boundary=" + boundary)
            .PUT(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
            .build();
    return HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray());
  }

  private static void writePart(ByteArrayOutputStream out, String boundary, String name, String filename, byte[] bytes)
      throws Exception {
    out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"; filename=\""
            + filename + "\"\r\nContent-Type: application/json\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    out.write(bytes);
    out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
  }

  private static JsonNode json(HttpResponse<byte[]> res) throws Exception {
    return JSON.readTree(res.body());
  }

  private static String text(HttpResponse<byte[]> res) {
    return new String(res.body(), StandardCharsets.UTF_8);
  }

  @Test
  void d11RunAndUploadsSurviveARestartAndTheSecondUploadAfterRestartCompletesTheEvaluation() throws Exception {
    SideDocuments aBase = T14Runs.side("A-base");
    SideDocuments aHead = T14Runs.side("A-head");
    String token;
    Map<String, Object> runBefore;

    // Phase 1: register and upload BASE, then shut the application down.
    try (ConfigurableApplicationContext first = start()) {
      String url = baseUrl(first);
      HttpResponse<byte[]> reg = register(url, T14Runs.runA());
      assertEquals(201, reg.statusCode(), text(reg));
      token = json(reg).get("uploadToken").textValue();
      HttpResponse<byte[]> base = upload(url, "BASE", token, aBase);
      assertEquals(201, base.statusCode(), text(base));
      JdbcClient jdbc = first.getBean(JdbcClient.class);
      runBefore = jdbc.sql("SELECT * FROM comparison_run WHERE run_id = CAST(:id AS uuid)")
          .param("id", RUN_A).query().singleRow();
      assertEquals(0, T14Runs.evaluationCount(jdbc, RUN_A, 1));
    }

    // Phase 2: a new application on the same database; the run, its token and BASE survived.
    Map<String, Object> evaluation;
    Map<String, Object> outbox;
    try (ConfigurableApplicationContext second = start()) {
      String url = baseUrl(second);
      JdbcClient jdbc = second.getBean(JdbcClient.class);
      assertEquals(runBefore, jdbc.sql("SELECT * FROM comparison_run WHERE run_id = CAST(:id AS uuid)")
          .param("id", RUN_A).query().singleRow());
      assertEquals(1, T14Runs.sideCount(jdbc, RUN_A, 1));
      assertArrayEquals(aBase.result(), (byte[]) T14Runs.sideRow(jdbc, RUN_A, 1, "BASE").get("scan_result"));

      HttpResponse<byte[]> repeatBase = upload(url, "BASE", token, aBase);
      assertEquals(200, repeatBase.statusCode(), text(repeatBase));
      HttpResponse<byte[]> head = upload(url, "HEAD", token, aHead);
      assertEquals(201, head.statusCode(), text(head));
      assertEquals("BLOCK", json(head).get("outcome").textValue());
      assertEquals(2, T14Runs.sideCount(jdbc, RUN_A, 1));
      assertEquals(1, T14Runs.evaluationCount(jdbc, RUN_A, 1));
      assertEquals(1, T14Runs.outboxCount(jdbc, RUN_A, 1));
      evaluation = T14Runs.evaluationRow(jdbc, RUN_A, 1);
      outbox = T14Runs.outboxRow(jdbc, RUN_A, 1);
      assertEquals("PENDING", outbox.get("state"));
      assertEquals(R1, outbox.get("head_sha"));
      assertEquals("failure", outbox.get("conclusion"));
    }

    // Phase 3: after another restart everything is still there and repeats change nothing.
    try (ConfigurableApplicationContext third = start()) {
      String url = baseUrl(third);
      JdbcClient jdbc = third.getBean(JdbcClient.class);
      assertEquals(200, upload(url, "HEAD", token, aHead).statusCode());
      assertEquals(200, upload(url, "BASE", token, aBase).statusCode());
      assertEquals(2, T14Runs.sideCount(jdbc, RUN_A, 1));
      Map<String, Object> evaluationAfter = T14Runs.evaluationRow(jdbc, RUN_A, 1);
      assertEquals(evaluation.get("id"), evaluationAfter.get("id"));
      assertEquals(evaluation.get("outcome"), evaluationAfter.get("outcome"));
      assertArrayEquals((byte[]) evaluation.get("decision_json"), (byte[]) evaluationAfter.get("decision_json"));
      assertArrayEquals((byte[]) evaluation.get("comparison_json"), (byte[]) evaluationAfter.get("comparison_json"));
      assertEquals(outbox, T14Runs.outboxRow(jdbc, RUN_A, 1));
      assertEquals(1, T14Runs.totalRows(jdbc, "evaluation"));
      assertEquals(1, T14Runs.totalRows(jdbc, "check_publication"));
      assertFalse(text(upload(url, "BASE", "wrong", aBase)).contains("uploadToken"));
    }
  }
}
