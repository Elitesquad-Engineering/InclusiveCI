package edu.sjsu.inclusiveci.githubintegration;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
/** G1: GitHub App JWT and PKCS#8 PEM loading with generated test keys (Req 6.1, 6.2). */
class GitHubAppJwtTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final KeyPair KEYS = GitHubTestKeys.RSA_2048;
  private static final String PEM = GitHubTestKeys.pkcs8Pem(KEYS);
  /** A fragment of the PEM body that must never appear in a message. */
  private static final String PEM_FRAGMENT = PEM.split("\n")[3];
  private static final Instant NOW = Instant.parse("2026-03-01T12:00:00Z");
  @TempDir Path dir;
  private static JsonNode decode(String part) throws Exception {
    return JSON.readTree(Base64.getUrlDecoder().decode(part));
  }
  private static boolean verifies(String jwt, PublicKey key) throws Exception {
    String[] p = jwt.split("\\.");
    Signature s = Signature.getInstance("SHA256withRSA");
    s.initVerify(key);
    s.update((p[0] + "." + p[1]).getBytes(StandardCharsets.US_ASCII));
    return s.verify(Base64.getUrlDecoder().decode(p[2]));
  }
  private static RSAPrivateKey key() {
    return GitHubAppJwt.parsePkcs8Pem(PEM);
  }
  @Test
  void jwtHasRs256HeaderBackdatedClaimsAndVerifiesWithThePublicKey() throws Exception {
    String jwt = new GitHubAppJwt("123456", key()).create(NOW);
    String[] parts = jwt.split("\\.", -1);
    assertThat(parts).hasSize(3);
    assertThat(jwt).doesNotContain("=").doesNotContain("+").doesNotContain("/");
    assertThat(decode(parts[0])).isEqualTo(JSON.readTree("{\"alg\":\"RS256\",\"typ\":\"JWT\"}"));
    JsonNode claims = decode(parts[1]);
    assertThat(claims.properties()).hasSize(3);
    assertThat(claims.get("iss").asText()).isEqualTo("123456");
    long iat = claims.get("iat").asLong();
    long exp = claims.get("exp").asLong();
    assertThat(iat).isEqualTo(NOW.getEpochSecond() - 60);
    assertThat(exp - iat).isEqualTo(600);
    assertThat(exp - NOW.getEpochSecond()).isPositive().isLessThanOrEqualTo(600);
    assertThat(verifies(jwt, KEYS.getPublic())).isTrue();
    assertThat(verifies(jwt, GitHubTestKeys.generate("RSA", 2048).getPublic())).isFalse();
    String forged = parts[0] + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(
        "{\"iat\":1,\"exp\":9999999999,\"iss\":\"123456\"}".getBytes(StandardCharsets.UTF_8)) + "." + parts[2];
    assertThat(verifies(forged, KEYS.getPublic())).isFalse();
  }
  @Test
  void clientIdIsAcceptedAsIssuerAndUnsafeAppIdsAreRejected() throws Exception {
    String jwt = new GitHubAppJwt("Iv23.abc_DEF-9", key()).create(NOW);
    assertThat(decode(jwt.split("\\.")[1]).get("iss").asText()).isEqualTo("Iv23.abc_DEF-9");
    for (String bad : new String[] {"", " ", "12\"3", "1 2", "a".repeat(65)}) {
      assertThatThrownBy(() -> new GitHubAppJwt(bad, key())).isInstanceOf(IllegalArgumentException.class);
    }
  }
  @Test
  void loadsPkcs8PemFileWithCrlfAndSurroundingWhitespace() throws Exception {
    Path file = GitHubTestKeys.writePem(dir, "\n  " + PEM.replace("\n", "\r\n") + "\n\n");
    GitHubAppJwt jwt = GitHubAppJwt.load("42", file.toString());
    assertThat(verifies(jwt.create(NOW), KEYS.getPublic())).isTrue();
    assertThat(jwt.toString()).isEqualTo("GitHubAppJwt[appId=42, key=<redacted>]");
  }
  @Test
  void missingFileReportsExistenceOnly() {
    Path missing = dir.resolve("absent-key-file.pem");
    assertThatThrownBy(() -> GitHubAppJwt.load("42", missing.toString()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("does not exist")
        .hasMessageNotContaining("absent-key-file")
        .hasNoCause();
    assertThatThrownBy(() -> GitHubAppJwt.load("42", dir.toString()))
        .hasMessageContaining("does not exist or is not a regular file");
  }
  @Test
  void rejectsPkcs1GarbageNonRsaAndShortKeysWithoutEchoingContents() {
    byte[] pkcs8 = KEYS.getPrivate().getEncoded();
    // A 2048-bit RSA PKCS#8 encoding wraps the PKCS#1 RSAPrivateKey after a fixed 26-byte prefix.
    byte[] pkcs1 = Arrays.copyOfRange(pkcs8, 26, pkcs8.length);
    String pkcs1Pem = GitHubTestKeys.pem("RSA PRIVATE KEY", pkcs1);
    assertThat(pkcs1Pem).contains("BEGIN RSA PRIVATE KEY");
    assertThatThrownBy(() -> GitHubAppJwt.parsePkcs8Pem(pkcs1Pem))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("PKCS#1")
        .hasMessageContaining("openssl pkcs8 -topk8");
    String[] rejected = {
      GitHubTestKeys.pem("PRIVATE KEY", pkcs1), // PKCS#1 bytes under a PKCS#8 label
      "-----BEGIN PRIVATE KEY-----\n" + PEM_FRAGMENT + "!!not base64!!\n-----END PRIVATE KEY-----\n",
      GitHubTestKeys.pem("PRIVATE KEY", "garbage-but-valid-base64".getBytes(StandardCharsets.US_ASCII)),
      "not a pem at all " + PEM_FRAGMENT,
      GitHubTestKeys.pem("PUBLIC KEY", KEYS.getPublic().getEncoded()),
      GitHubTestKeys.pkcs8Pem(GitHubTestKeys.generate("EC", 256)),
      PEM + PEM, // two keys
      ""
    };
    for (String pem : rejected) {
      assertThatThrownBy(() -> new GitHubAppJwt("42", GitHubAppJwt.parsePkcs8Pem(pem)))
          .isInstanceOf(IllegalArgumentException.class)
          .hasNoCause()
          .satisfies(e -> assertThat(e.getMessage()).doesNotContain(PEM_FRAGMENT).doesNotContain("garbage"));
    }
    RSAPrivateKey shortKey = GitHubAppJwt.parsePkcs8Pem(GitHubTestKeys.pkcs8Pem(GitHubTestKeys.generate("RSA", 1024)));
    assertThatThrownBy(() -> new GitHubAppJwt("42", shortKey)).hasMessageContaining("2048");
  }
  @Test
  void unreadableKeyFileFailsStartupMessageWithoutContents() {
    Path file = GitHubTestKeys.writePem(dir, "-----BEGIN RSA PRIVATE KEY-----\n" + PEM_FRAGMENT + "\n-----END RSA PRIVATE KEY-----\n");
    assertThatThrownBy(() -> GitHubAppJwt.load("42", file.toString()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("exists but is a PKCS#1 key")
        .hasMessageNotContaining(PEM_FRAGMENT)
        .hasMessageNotContaining(file.toString())
        .hasNoCause();
  }
}
