package edu.sjsu.inclusiveci.githubintegration;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
/** Test-only RSA keys generated per JVM run; no real credential is ever used or stored. */
final class GitHubTestKeys {
  static final KeyPair RSA_2048 = generate("RSA", 2048);
  private GitHubTestKeys() {}
  static KeyPair generate(String algorithm, int bits) {
    try {
      KeyPairGenerator g = KeyPairGenerator.getInstance(algorithm);
      g.initialize(bits);
      return g.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
  /** The base64 body of a PEM, 64 characters per line. */
  static String base64Body(byte[] der) {
    return Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
  }
  static String pem(String label, byte[] der) {
    return "-----BEGIN " + label + "-----\n" + base64Body(der) + "\n-----END " + label + "-----\n";
  }
  /** PKCS#8 PEM ({@code BEGIN PRIVATE KEY}) of the key pair's private key. */
  static String pkcs8Pem(KeyPair kp) {
    return pem("PRIVATE KEY", kp.getPrivate().getEncoded());
  }
  static Path writePem(Path dir, String pem) {
    try {
      return Files.writeString(dir.resolve("test-app-key.pem"), pem, StandardCharsets.US_ASCII);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
