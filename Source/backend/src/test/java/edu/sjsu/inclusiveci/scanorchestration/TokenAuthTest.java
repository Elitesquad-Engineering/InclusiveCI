package edu.sjsu.inclusiveci.scanorchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** {@link TokenAuth} without Spring (Req 3.1, 3.2). Token values are dummies. */
class TokenAuthTest {

  private static final String TOKEN = "dummy-operator-token-for-unit-tests-000";

  @Test
  void acceptsOnlyTheConfiguredBearerToken() {
    TokenAuth auth = new TokenAuth(TOKEN);
    assertTrue(auth.isOperator("Bearer " + TOKEN));
    assertTrue(auth.isOperator("bearer " + TOKEN), "the scheme is case-insensitive");
    assertFalse(auth.isOperator(null));
    assertFalse(auth.isOperator(""));
    assertFalse(auth.isOperator("Bearer "));
    assertFalse(auth.isOperator(TOKEN));
    assertFalse(auth.isOperator("Basic " + TOKEN));
    assertFalse(auth.isOperator("Bearer " + TOKEN + " "));
    assertFalse(auth.isOperator("Bearer " + TOKEN.toUpperCase()));
  }

  @Test
  void anOperatorTokenShorterThan32CharactersOrMissingRejectsEveryCall() {
    String shortToken = "x".repeat(TokenAuth.MIN_OPERATOR_TOKEN_LENGTH - 1);
    assertFalse(new TokenAuth(shortToken).isOperator("Bearer " + shortToken));
    assertFalse(new TokenAuth("").isOperator("Bearer "));
    assertFalse(new TokenAuth("").isOperator(null));
    assertFalse(new TokenAuth(null).isOperator("Bearer null"));
    String exact = "y".repeat(TokenAuth.MIN_OPERATOR_TOKEN_LENGTH);
    assertTrue(new TokenAuth(exact).isOperator("Bearer " + exact));
  }

  @Test
  void uploadTokensAreRandomBase64UrlAndMatchOnlyTheirStoredSha256() {
    TokenAuth auth = new TokenAuth(TOKEN);
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < 100; i++) {
      String t = auth.newUploadToken();
      assertTrue(t.matches("^[A-Za-z0-9_-]{43}$"), t);
      assertTrue(seen.add(t), "duplicate token");
    }
    String token = seen.iterator().next();
    String stored = TokenAuth.sha256Hex(token);
    assertTrue(stored.matches("^[0-9a-f]{64}$"));
    assertTrue(TokenAuth.matchesUploadToken("Bearer " + token, stored));
    assertFalse(TokenAuth.matchesUploadToken("Bearer " + token + "x", stored));
    assertFalse(TokenAuth.matchesUploadToken(null, stored));
    assertFalse(TokenAuth.matchesUploadToken("Bearer " + token, null));
    assertFalse(TokenAuth.matchesUploadToken("Bearer " + token, "not-hex"));
  }

  @Test
  void sha256HexMatchesTheStandardTestVector() {
    assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", TokenAuth.sha256Hex("abc"));
  }

  @Test
  void bearerExtractsTheCredential() {
    assertEquals(Optional.of("abc"), TokenAuth.bearer("Bearer abc"));
    assertEquals(Optional.empty(), TokenAuth.bearer("Bearer    "));
    assertEquals(Optional.empty(), TokenAuth.bearer("Token abc"));
  }
}
