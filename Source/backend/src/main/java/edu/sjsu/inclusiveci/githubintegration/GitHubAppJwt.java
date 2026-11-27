package edu.sjsu.inclusiveci.githubintegration;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import java.util.regex.Pattern;
/**
 * GitHub App JSON Web Token (Req 6.1): RS256 over {@code {"alg":"RS256","typ":"JWT"}} and {@code
 * {"iat":…,"exp":…,"iss":"<app id>"}}, with {@code iat} {@value #BACKDATE_SECONDS} s in the past
 * (clock drift) and {@code exp} {@value #LIFETIME_SECONDS} s after {@code iat}, so the token is
 * valid for at most 10 minutes. JDK crypto only.
 *
 * <p>The private key comes from a PKCS#8 PEM file ({@code -----BEGIN PRIVATE KEY-----}); GitHub
 * downloads PKCS#1 ({@code BEGIN RSA PRIVATE KEY}), which is rejected with a conversion hint.
 * Errors report only whether the file exists and why it was rejected: never the path's contents,
 * the key, or a JWT. {@link #toString()} shows the app ID only.
 */
final class GitHubAppJwt {
  static final long BACKDATE_SECONDS = 60;
  static final long LIFETIME_SECONDS = 600;
  static final int MIN_KEY_BITS = 2048;
  /** Numeric App ID or Client ID; restricted so it needs no JSON escaping. */
  private static final Pattern APP_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
  private static final String SETTING = "inclusiveci.github.private-key-path (INCLUSIVECI_GITHUB_PRIVATE_KEY_PATH)";
  private static final String PKCS8_BEGIN = "-----BEGIN PRIVATE KEY-----";
  private static final String PKCS8_END = "-----END PRIVATE KEY-----";
  private static final String HEADER = b64url("{\"alg\":\"RS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
  private final String appId;
  private final RSAPrivateKey key;
  GitHubAppJwt(String appId, RSAPrivateKey key) {
    if (appId == null || !APP_ID.matcher(appId).matches()) {
      throw new IllegalArgumentException("GitHub App ID: must be 1-64 letters, digits, '.', '_' or '-'");
    }
    this.appId = appId;
    this.key = Objects.requireNonNull(key, "key");
    if (key.getModulus().bitLength() < MIN_KEY_BITS) {
      throw new IllegalArgumentException("GitHub App private key: RSA key shorter than " + MIN_KEY_BITS + " bits");
    }
  }
  /**
   * Reads the PKCS#8 PEM key at {@code keyPath}. Failure messages name the setting and say whether
   * the file exists, nothing else.
   */
  static GitHubAppJwt load(String appId, String keyPath) {
    Path path;
    try {
      path = Path.of(Objects.requireNonNull(keyPath, "keyPath").trim());
    } catch (InvalidPathException e) {
      throw new IllegalStateException("GitHub App private key: " + SETTING + " is not a valid path");
    }
    if (!Files.isRegularFile(path)) {
      throw new IllegalStateException("GitHub App private key: file named by " + SETTING
          + " does not exist or is not a regular file");
    }
    byte[] pem;
    try {
      pem = Files.readAllBytes(path);
    } catch (IOException | SecurityException e) {
      throw new IllegalStateException("GitHub App private key: file named by " + SETTING + " exists but cannot be read");
    }
    try {
      return new GitHubAppJwt(appId, parsePkcs8Pem(new String(pem, StandardCharsets.US_ASCII)));
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException("GitHub App private key: file named by " + SETTING + " exists but "
          + e.getMessage());
    } finally {
      Arrays.fill(pem, (byte) 0);
    }
  }
  /**
   * Parses one PKCS#8 PEM RSA private key. Messages never include any of the input.
   *
   * @throws IllegalArgumentException if the text is PKCS#1, not PEM, not base64, or not an RSA key
   */
  static RSAPrivateKey parsePkcs8Pem(String pem) {
    String text = Objects.requireNonNull(pem, "pem").strip();
    if (text.startsWith("-----BEGIN RSA PRIVATE KEY-----")) {
      throw new IllegalArgumentException("is a PKCS#1 key; convert it with "
          + "'openssl pkcs8 -topk8 -nocrypt -in app.pem -out app-pkcs8.pem'");
    }
    if (!text.startsWith(PKCS8_BEGIN) || !text.endsWith(PKCS8_END)) {
      throw new IllegalArgumentException("is not a PKCS#8 PEM private key (expected " + PKCS8_BEGIN + ")");
    }
    String body = text.substring(PKCS8_BEGIN.length(), text.length() - PKCS8_END.length());
    if (body.contains("-----")) {
      throw new IllegalArgumentException("must contain exactly one PKCS#8 PEM private key");
    }
    byte[] der;
    try {
      der = Base64.getDecoder().decode(body.replaceAll("\\s", "")); // strict: no ignored characters
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("is not valid base64 PEM");
    }
    PrivateKey k;
    try {
      k = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
    } catch (GeneralSecurityException | RuntimeException e) {
      // the cause is dropped: provider messages may describe the encoded key
      throw new IllegalArgumentException("is not a PKCS#8 RSA private key");
    } finally {
      Arrays.fill(der, (byte) 0);
    }
    if (!(k instanceof RSAPrivateKey rsa)) throw new IllegalArgumentException("is not an RSA private key");
    return rsa;
  }
  /** A JWT issued for {@code now}: {@code iat = now − 60 s}, {@code exp = iat + 600 s}. */
  String create(Instant now) {
    long iat = now.getEpochSecond() - BACKDATE_SECONDS;
    long exp = iat + LIFETIME_SECONDS;
    String claims = b64url(("{\"iat\":" + iat + ",\"exp\":" + exp + ",\"iss\":\"" + appId + "\"}")
        .getBytes(StandardCharsets.UTF_8));
    String signingInput = HEADER + "." + claims;
    try {
      Signature s = Signature.getInstance("SHA256withRSA");
      s.initSign(key);
      s.update(signingInput.getBytes(StandardCharsets.US_ASCII));
      return signingInput + "." + b64url(s.sign());
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("GitHub App JWT signing failed: " + e.getClass().getSimpleName());
    }
  }
  String appId() {
    return appId;
  }
  private static String b64url(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
  @Override
  public String toString() {
    return "GitHubAppJwt[appId=" + appId + ", key=<redacted>]";
  }
}
