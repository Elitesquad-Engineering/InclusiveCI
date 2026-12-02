package edu.sjsu.inclusiveci.scanorchestration;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

/**
 * {@code PUT /api/v1/runs/{runId}/attempts/{attempt}/sides/{side}}: evidence upload (Req 4.1 to 4.5).
 *
 * <p>The run's upload token is checked first. An unknown run, a malformed run ID or attempt, and a
 * wrong token all get the same 401 response, so run IDs cannot be probed. Then the request must be
 * {@code multipart/form-data} with exactly one file part {@code scanResult} and one {@code
 * provenance}, each 1 byte to 1 MiB. Other parts are ignored; nothing in the upload can change the
 * registered comparison identity. Responses: 201 stored, 200 identical repeat, 409 conflicting
 * repeat, 400 malformed, 401, 413, 500 (rolled back, no details).
 */
@RestController
class UploadController {

  static final long MAX_PART_BYTES = 1024L * 1024L;
  static final String SCAN_RESULT_PART = "scanResult";
  static final String PROVENANCE_PART = "provenance";

  private static final Logger LOG = LoggerFactory.getLogger(UploadController.class);

  private final IngestionService service;

  UploadController(IngestionService service) {
    this.service = service;
  }

  @PutMapping(
      path = "/api/v1/runs/{runId}/attempts/{attempt}/sides/{side}",
      produces = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<Map<String, Object>> upload(
      @PathVariable("runId") String runId,
      @PathVariable("attempt") String attemptText,
      @PathVariable("side") String sideText,
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      HttpServletRequest request) {
    Integer attempt = parseAttempt(attemptText);
    boolean validKey = attempt != null && RunRegistrationService.LOWERCASE_UUID.matcher(runId).matches();
    if (!validKey) {
      TokenAuth.matchesUploadToken(authorization, null); // same hashing work as a lookup miss
      return unauthorized();
    }
    if (!service.authenticate(runId, attempt, authorization)) {
      return unauthorized();
    }
    Side side = Side.parse(sideText).orElse(null);
    if (side == null) return badRequest("side: must be BASE or HEAD");
    if (!(request instanceof MultipartHttpServletRequest multipart)) {
      return badRequest("body: must be multipart/form-data");
    }
    byte[] scanResult;
    byte[] provenance;
    try {
      scanResult = part(multipart, SCAN_RESULT_PART);
      provenance = part(multipart, PROVENANCE_PART);
    } catch (PartException e) {
      return ResponseEntity.status(e.status).body(error(e.getMessage()));
    }

    IngestionService.Result result;
    try {
      result = service.ingest(runId, attempt, authorization, side, scanResult, provenance);
    } catch (RuntimeException e) {
      // Rolled back. Only the exception type is logged: messages may quote stored values.
      LOG.error("Upload of side {} failed and was rolled back ({})", side, e.getClass().getName());
      return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(error("internal error"));
    }
    return switch (result) {
      case IngestionService.Result.Unauthorized u -> unauthorized();
      case IngestionService.Result.Conflict c ->
          ResponseEntity.status(HttpStatus.CONFLICT)
              .body(error("side " + side + " is already stored with different documents"));
      case IngestionService.Result.Identical i -> ResponseEntity.ok(body(runId, attempt, side, "identical", null));
      case IngestionService.Result.Stored s ->
          ResponseEntity.status(HttpStatus.CREATED).body(body(runId, attempt, side, "stored", s.outcome().orElse(null)));
    };
  }

  private static byte[] part(MultipartHttpServletRequest request, String name) {
    List<MultipartFile> files = request.getFiles(name);
    if (files.size() != 1) throw new PartException(HttpStatus.BAD_REQUEST, name + ": exactly one file part required");
    MultipartFile file = files.get(0);
    if (file.getSize() > MAX_PART_BYTES) throw new PartException(HttpStatus.CONTENT_TOO_LARGE, name + ": larger than 1 MiB");
    if (file.getSize() == 0) throw new PartException(HttpStatus.BAD_REQUEST, name + ": must not be empty");
    byte[] bytes;
    try {
      bytes = file.getBytes();
    } catch (IOException e) {
      throw new PartException(HttpStatus.BAD_REQUEST, name + ": cannot be read");
    }
    if (bytes.length > MAX_PART_BYTES) throw new PartException(HttpStatus.CONTENT_TOO_LARGE, name + ": larger than 1 MiB");
    return bytes;
  }

  private static Integer parseAttempt(String text) {
    if (text == null || !text.matches("^[1-9][0-9]{0,2}$")) return null;
    int value = Integer.parseInt(text);
    return value <= 100 ? value : null;
  }

  private static Map<String, Object> body(String runId, int attempt, Side side, String result, String outcome) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("runId", runId);
    out.put("attempt", attempt);
    out.put("side", side.name());
    out.put("result", result);
    out.put("evaluated", outcome != null);
    if (outcome != null) out.put("outcome", outcome);
    return out;
  }

  private static ResponseEntity<Map<String, Object>> unauthorized() {
    return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
        .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
        .body(error("unauthorized"));
  }

  private static ResponseEntity<Map<String, Object>> badRequest(String message) {
    return ResponseEntity.badRequest().body(error(message));
  }

  private static Map<String, Object> error(String message) {
    return Map.of("error", message);
  }

  private static final class PartException extends RuntimeException {
    private final HttpStatus status;

    PartException(HttpStatus status, String message) {
      super(message, null, false, false);
      this.status = status;
    }
  }
}
