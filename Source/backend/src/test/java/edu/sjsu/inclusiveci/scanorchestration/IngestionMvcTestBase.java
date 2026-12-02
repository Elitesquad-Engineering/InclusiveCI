package edu.sjsu.inclusiveci.scanorchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.sjsu.inclusiveci.DatabaseSpringTest;
import edu.sjsu.inclusiveci.DatabaseTestSupport;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.SideDocuments;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * MockMvc helpers for upload tests on the real PostgreSQL test database. The T14 documents carry a
 * fixed run identity (repository 1, pull request 1, run A or B, attempt 1), so every test starts
 * from a freshly cleaned and migrated test schema.
 */
abstract class IngestionMvcTestBase extends DatabaseSpringTest {

  static final ObjectMapper JSON = new ObjectMapper();
  static final String OPERATOR = "Bearer " + TEST_OPERATOR_TOKEN;

  @Autowired WebApplicationContext context;
  @Autowired JdbcClient jdbc;

  MockMvc mvc;

  @BeforeEach
  void freshSchemaAndMockMvc() {
    DatabaseTestSupport.cleanAndMigrate();
    mvc = MockMvcBuilders.webAppContextSetup(context).build();
  }

  /** Registers the run and returns its upload token. */
  String register(Map<String, Object> registration) throws Exception {
    MockHttpServletResponse res =
        mvc.perform(post("/api/v1/runs")
                .header(HttpHeaders.AUTHORIZATION, OPERATOR)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(registration)))
            .andReturn()
            .getResponse();
    assertEquals(201, res.getStatus(), res.getContentAsString());
    return JSON.readTree(res.getContentAsByteArray()).get("uploadToken").textValue();
  }

  MockHttpServletResponse upload(String runId, Object attempt, String side, String token, SideDocuments docs)
      throws Exception {
    return upload(runId, attempt, side, token, docs.result(), docs.provenance());
  }

  MockHttpServletResponse upload(
      String runId, Object attempt, String side, String token, byte[] scanResult, byte[] provenance)
      throws Exception {
    MockMultipartHttpServletRequestBuilder req = uploadRequest(runId, attempt, side, token);
    if (scanResult != null) req.file(scanResultPart(scanResult));
    if (provenance != null) req.file(provenancePart(provenance));
    return mvc.perform(req).andReturn().getResponse();
  }

  MockMultipartHttpServletRequestBuilder uploadRequest(String runId, Object attempt, String side, String token) {
    MockMultipartHttpServletRequestBuilder req =
        multipart(HttpMethod.PUT, "/api/v1/runs/{runId}/attempts/{attempt}/sides/{side}", runId, attempt, side);
    if (token != null) req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    return req;
  }

  static MockMultipartFile scanResultPart(byte[] bytes) {
    return new MockMultipartFile("scanResult", "scan-result.json", MediaType.APPLICATION_JSON_VALUE, bytes);
  }

  static MockMultipartFile provenancePart(byte[] bytes) {
    return new MockMultipartFile("provenance", "provenance.json", MediaType.APPLICATION_JSON_VALUE, bytes);
  }

  static JsonNode json(MockHttpServletResponse res) throws Exception {
    return JSON.readTree(res.getContentAsByteArray());
  }
}
