package edu.sjsu.inclusiveci.scanorchestration;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/v1/runs}: trusted run registration (Req 3.1 to 3.5).
 *
 * <p>The operator token is checked before the body is parsed, so an unauthenticated caller gets
 * 401 whatever it sends and nothing is stored. Responses: 201 new run (upload token returned once),
 * 200 identical repeat (token rotated, previous token invalid), 400 malformed, 409 run key reused
 * with different values, 413 body over 64 KiB, 422 manifest hash not the trusted one. The body
 * must be a JSON object with exactly typed fields; unknown fields are ignored and can never
 * influence the stored comparison identity.
 */
@RestController
class RunRegistrationController {

  static final int MAX_BODY_BYTES = 64 * 1024;
  private static final ObjectMapper JSON =
      new ObjectMapper()
          .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  private final TokenAuth tokens;
  private final RunRegistrationService service;

  RunRegistrationController(TokenAuth tokens, RunRegistrationService service) {
    this.tokens = tokens;
    this.service = service;
  }

  @PostMapping(path = "/api/v1/runs", produces = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<Map<String, Object>> register(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestBody(required = false) byte[] body) {
    if (!tokens.isOperator(authorization)) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
          .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
          .body(error("unauthorized"));
    }
    if (body != null && body.length > MAX_BODY_BYTES) {
      return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).body(error("body too large"));
    }
    RunRegistration registration;
    try {
      registration = parse(body);
    } catch (RunRegistrationService.InvalidRegistrationException e) {
      return ResponseEntity.badRequest().body(error(e.getMessage()));
    }
    RunRegistrationService.Result result;
    try {
      result = service.register(registration);
    } catch (RunRegistrationService.InvalidRegistrationException e) {
      return ResponseEntity.badRequest().body(error(e.getMessage()));
    } catch (RunRegistrationService.ManifestMismatchException e) {
      return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT).body(error(e.getMessage()));
    }
    return switch (result) {
      case RunRegistrationService.Result.Created c -> issued(HttpStatus.CREATED, registration, c.uploadToken());
      case RunRegistrationService.Result.TokenRotated t -> issued(HttpStatus.OK, registration, t.uploadToken());
      case RunRegistrationService.Result.Conflict c ->
          ResponseEntity.status(HttpStatus.CONFLICT)
              .body(error("run " + registration.runId() + " attempt " + registration.attempt()
                  + " is already registered with different values"));
    };
  }

  private static ResponseEntity<Map<String, Object>> issued(HttpStatus status, RunRegistration r, String token) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("runId", r.runId());
    out.put("attempt", r.attempt());
    out.put("uploadToken", token);
    return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(out);
  }

  private static Map<String, Object> error(String message) {
    return Map.of("error", message);
  }

  static RunRegistration parse(byte[] body) {
    if (body == null || body.length == 0) throw invalid("body: must be a JSON object");
    JsonNode root;
    try {
      root = JSON.readTree(body);
    } catch (JsonProcessingException e) {
      throw invalid("body: must be well-formed JSON");
    } catch (IOException e) {
      throw invalid("body: cannot be read");
    }
    if (root == null || !root.isObject()) throw invalid("body: must be a JSON object");
    return new RunRegistration(
        longField(root, "repositoryId"),
        textField(root, "repositoryFullName"),
        longField(root, "installationId"),
        intField(root, "pullRequestNumber"),
        textField(root, "runId"),
        intField(root, "attempt"),
        textField(root, "baseSelection"),
        textField(root, "baseSha"),
        textField(root, "headSha"),
        textField(root, "manifestSha256"),
        textField(root, "configurationHash"),
        textField(root, "scannerRevision"));
  }

  private static String textField(JsonNode root, String name) {
    JsonNode n = root.get(name);
    if (n == null || !n.isTextual()) throw invalid(name + ": must be a string");
    return n.textValue();
  }

  private static long longField(JsonNode root, String name) {
    JsonNode n = root.get(name);
    if (n == null || !n.isIntegralNumber() || !n.canConvertToLong()) throw invalid(name + ": must be an integer");
    return n.longValue();
  }

  private static int intField(JsonNode root, String name) {
    JsonNode n = root.get(name);
    if (n == null || !n.isIntegralNumber() || !n.canConvertToInt()) throw invalid(name + ": must be an integer");
    return n.intValue();
  }

  private static RunRegistrationService.InvalidRegistrationException invalid(String message) {
    return new RunRegistrationService.InvalidRegistrationException(message);
  }
}
