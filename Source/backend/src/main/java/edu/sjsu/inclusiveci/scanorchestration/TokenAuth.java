package edu.sjsu.inclusiveci.scanorchestration;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Bearer-token checks for Scan Orchestration (durable-integration Req 3.1, 3.2).
 *
 * <p>The operator token comes from {@code inclusiveci.operator-token} ({@code
 * INCLUSIVECI_OPERATOR_TOKEN}). A missing token or one shorter than {@value
 * #MIN_OPERATOR_TOKEN_LENGTH} characters disables operator access: every operator call is rejected.
 * Comparisons hash both sides with SHA-256 and compare the fixed-length digests with {@link
 * MessageDigest#isEqual}, so the time taken does not depend on how many characters match.
 *
 * <p>Upload tokens are 32 random bytes, base64url without padding; only their SHA-256 hex is
 * stored. No token value is ever logged or included in an exception.
 */
@Component
class TokenAuth {

  static final int MIN_OPERATOR_TOKEN_LENGTH = 32;
  private static final Logger LOG = LoggerFactory.getLogger(TokenAuth.class);
  private static final String BEARER = "Bearer ";
  private static final int UPLOAD_TOKEN_BYTES = 32;

  private final byte[] operatorTokenDigest;
  private final SecureRandom random = new SecureRandom();

  TokenAuth(@Value("${inclusiveci.operator-token:}") String operatorToken) {
    if (operatorToken == null || operatorToken.length() < MIN_OPERATOR_TOKEN_LENGTH) {
      operatorTokenDigest = null;
      LOG.warn(
          "Operator token is not configured or shorter than {} characters; operator endpoints reject every request",
          MIN_OPERATOR_TOKEN_LENGTH);
    } else {
      operatorTokenDigest = sha256(operatorToken);
    }
  }

  /** Whether {@code authorizationHeader} carries the configured operator token. */
  boolean isOperator(String authorizationHeader) {
    Optional<String> presented = bearer(authorizationHeader);
    // Hash even when operator access is disabled, so both paths do the same work.
    byte[] digest = sha256(presented.orElse(""));
    return operatorTokenDigest != null
        && presented.isPresent()
        && MessageDigest.isEqual(operatorTokenDigest, digest);
  }

  /** A new random upload token, returned to the operator once and never stored in clear. */
  String newUploadToken() {
    byte[] bytes = new byte[UPLOAD_TOKEN_BYTES];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  /** Whether {@code authorizationHeader} carries the upload token whose SHA-256 hex is stored. */
  static boolean matchesUploadToken(String authorizationHeader, String storedSha256Hex) {
    Optional<String> presented = bearer(authorizationHeader);
    byte[] digest = sha256(presented.orElse(""));
    byte[] stored;
    try {
      stored = storedSha256Hex == null ? null : HexFormat.of().parseHex(storedSha256Hex);
    } catch (IllegalArgumentException e) {
      stored = null;
    }
    return stored != null && presented.isPresent() && MessageDigest.isEqual(stored, digest);
  }

  /** Lowercase hex SHA-256 of the token's UTF-8 bytes; the only stored form of an upload token. */
  static String sha256Hex(String token) {
    return HexFormat.of().formatHex(sha256(token));
  }

  /** The non-empty credential of an {@code Authorization: Bearer <token>} header (scheme case-insensitive). */
  static Optional<String> bearer(String header) {
    if (header == null || header.length() <= BEARER.length()) return Optional.empty();
    if (!header.regionMatches(true, 0, BEARER, 0, BEARER.length())) return Optional.empty();
    String token = header.substring(BEARER.length());
    return token.isBlank() ? Optional.empty() : Optional.of(token);
  }

  private static byte[] sha256(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }
}
