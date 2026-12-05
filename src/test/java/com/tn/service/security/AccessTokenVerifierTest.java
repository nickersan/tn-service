package com.tn.service.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.Signature;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;

import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import com.tn.service.logging.RequestBaggage;

class AccessTokenVerifierTest
{
  private static final String ISSUER = "tn";
  private static final String SUBJECT = "891661201065939929";
  private static final String ACCESS = "access";
  private static final KeyPair KEY_PAIR = Jwts.SIG.RS256.keyPair().build();
  private static final KeyPair OTHER_KEY_PAIR = Jwts.SIG.RS256.keyPair().build();
  private static final String PUBLIC_KEY = Base64.getEncoder().encodeToString(KEY_PAIR.getPublic().getEncoded());
  private static final String API = "https://api.example.test";
  private static final String MCP = "https://mcp.example.test";
  private static final String MEMBER_CLAIM = "https://example.test/member_id";

  private final AccessTokenVerifier accessTokenVerifier = new AccessTokenVerifier(KEY_PAIR.getPublic(), ISSUER);

  @Test
  void shouldReturnTheSubjectOfAValidAccessToken()
  {
    String token = token(KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes());

    assertEquals(Optional.of(SUBJECT), accessTokenVerifier.subject(token));
    assertEquals(SUBJECT, accessTokenVerifier.subjectRequired(token));
  }

  @Test
  void shouldAcceptABase64PublicKeyIncludingWhitespace() throws Exception
  {
    String publicKey = Base64.getMimeEncoder().encodeToString(KEY_PAIR.getPublic().getEncoded());

    assertEquals(SUBJECT, new AccessTokenVerifier(publicKey, ISSUER).subjectRequired(token(KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes())));
  }

  @Test
  void shouldReturnNoSubjectForAValidAccessTokenWithoutOne()
  {
    assertEquals(Optional.empty(), accessTokenVerifier.subject(token(KEY_PAIR, ISSUER, null, ACCESS, inTenMinutes())));
    assertEquals(Optional.empty(), accessTokenVerifier.subject(token(KEY_PAIR, ISSUER, " ", ACCESS, inTenMinutes())));
  }

  @Test
  void shouldRejectAValidAccessTokenWithoutASubjectWhenOneIsRequired()
  {
    String token = token(KEY_PAIR, ISSUER, null, ACCESS, inTenMinutes());

    assertRejected(() -> accessTokenVerifier.subjectRequired(token));
  }

  @Test
  void shouldRejectARefreshToken()
  {
    assertRejected(token(KEY_PAIR, ISSUER, SUBJECT, "refresh", inTenMinutes()));
  }

  @Test
  void shouldRejectATokenWithoutATokenUse()
  {
    assertRejected(token(KEY_PAIR, ISSUER, SUBJECT, null, inTenMinutes()));
  }

  @Test
  void shouldRejectATokenWhoseTokenUseIsNotAString()
  {
    assertRejected(token(KEY_PAIR, ISSUER, SUBJECT, 1, inTenMinutes()));
  }

  @Test
  void shouldRejectAnExpiredToken()
  {
    assertRejected(token(KEY_PAIR, ISSUER, SUBJECT, ACCESS, Instant.now().minus(1, ChronoUnit.MINUTES)));
  }

  @Test
  void shouldRejectATokenSignedByAnotherKey()
  {
    assertRejected(token(OTHER_KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes()));
  }

  @Test
  void shouldRejectATokenFromAnotherIssuer()
  {
    assertRejected(token(KEY_PAIR, "someone-else", SUBJECT, ACCESS, inTenMinutes()));
  }

  @Test
  void shouldRejectAMissingOrMalformedToken()
  {
    assertRejected((String)null);
    assertRejected(" ");
    assertRejected("not-a-jwt");
  }

  @Test
  void shouldReturnTheRolesOfAValidAccessTokenInOrder()
  {
    String token = token(KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes(), List.of("system-administrator", "support"));

    assertEquals(List.of("system-administrator", "support"), accessTokenVerifier.roles(token));
    assertTrue(accessTokenVerifier.hasRole(token, "system-administrator"));
    assertTrue(accessTokenVerifier.hasRole(token, "support"));
    assertFalse(accessTokenVerifier.hasRole(token, "moderator"));
  }

  @Test
  void shouldReturnNoRolesForAnAccessTokenWithoutTheClaimOrWithAnEmptyOne()
  {
    String without = token(KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes());
    String empty = token(KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes(), List.of());

    assertEquals(List.of(), accessTokenVerifier.roles(without));
    assertEquals(List.of(), accessTokenVerifier.roles(empty));
    assertFalse(accessTokenVerifier.hasRole(without, "system-administrator"));
  }

  @Test
  void shouldNotMatchARoleByPrefixOrCase()
  {
    String token = token(KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes(), List.of("system-administrator"));

    assertFalse(accessTokenVerifier.hasRole(token, "system"));
    assertFalse(accessTokenVerifier.hasRole(token, "System-Administrator"));
  }

  @Test
  void shouldRejectRolesOnARefreshToken()
  {
    String token = token(KEY_PAIR, ISSUER, SUBJECT, "refresh", inTenMinutes(), List.of("system-administrator"));

    assertRejected(() -> accessTokenVerifier.roles(token));
    assertRejected(() -> accessTokenVerifier.hasRole(token, "system-administrator"));
  }

  @Test
  void shouldRejectRolesOnAnInvalidToken()
  {
    assertRejected(() -> accessTokenVerifier.roles(token(OTHER_KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes(), List.of("system-administrator"))));
    assertRejected(() -> accessTokenVerifier.roles(token(KEY_PAIR, "someone-else", SUBJECT, ACCESS, inTenMinutes(), List.of("system-administrator"))));
    assertRejected(() -> accessTokenVerifier.roles(token(KEY_PAIR, ISSUER, SUBJECT, ACCESS, Instant.now().minus(1, ChronoUnit.MINUTES), List.of("system-administrator"))));
    assertRejected(() -> accessTokenVerifier.roles(null));
    assertRejected(() -> accessTokenVerifier.hasRole("not-a-jwt", "system-administrator"));
  }

  @Test
  void shouldRejectRolesThatAreNotAListOfStrings()
  {
    assertRejected(() -> accessTokenVerifier.roles(token(KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes(), "system-administrator")));
    assertRejected(() -> accessTokenVerifier.roles(token(KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes(), List.of(1, 2))));
  }

  @Test
  void shouldPutTheSubjectOfAnAcceptedTokenInTheRequestsBaggage()
  {
    List<String> baggage = inRequestWithBaggage();

    try
    {
      accessTokenVerifier.subject(token(KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes()));
      accessTokenVerifier.subject(token(KEY_PAIR, ISSUER, null, ACCESS, inTenMinutes()));
    }
    finally
    {
      RequestContextHolder.resetRequestAttributes();
    }

    assertEquals(List.of("user.id=" + SUBJECT), baggage);
  }

  @Test
  void shouldPutNothingInTheRequestsBaggageForARejectedToken()
  {
    List<String> baggage = inRequestWithBaggage();

    try
    {
      assertRejected(token(KEY_PAIR, ISSUER, SUBJECT, "refresh", inTenMinutes()));
      assertRejected(token(OTHER_KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes()));
    }
    finally
    {
      RequestContextHolder.resetRequestAttributes();
    }

    assertTrue(baggage.isEmpty());
  }

  @Test
  @DisplayName("A verifier from a pasted key")
  void shouldVerifyWithAPastedKeyFromProperties()
  {
    String publicKey = Base64.getMimeEncoder().encodeToString(KEY_PAIR.getPublic().getEncoded());

    AccessTokenVerifier verifier = AccessTokenVerifier.of(properties(publicKey, List.of(), null, null));

    assertEquals(SUBJECT, verifier.subjectRequired(token(KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes())));
    assertRejected(() -> verifier.subject(token(OTHER_KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes())));
    assertRejected(() -> verifier.subject(token(KEY_PAIR, "someone-else", SUBJECT, ACCESS, inTenMinutes())));
  }

  @Test
  void shouldNotMakeAVerifierFromInvalidProperties()
  {
    URI jwksUri = URI.create("https://issuer.test/v1/keys");

    assertThrows(IllegalArgumentException.class, () -> AccessTokenVerifier.of(new AccessTokenVerifierProperties(null, jwksUri, null, null, null, null)));
    assertThrows(IllegalArgumentException.class, () -> AccessTokenVerifier.of(new AccessTokenVerifierProperties(" ", jwksUri, null, null, null, null)));
    assertThrows(IllegalArgumentException.class, () -> AccessTokenVerifier.of(new AccessTokenVerifierProperties(ISSUER, jwksUri, PUBLIC_KEY, null, null, null)));
    assertThrows(IllegalArgumentException.class, () -> AccessTokenVerifier.of(properties("bm90IGEga2V5", List.of(), null, null)));
  }

  @Test
  @DisplayName("A token without token_use is a standard access token")
  void shouldAcceptATokenWithoutATokenUseFromAVerifierMadeFromProperties()
  {
    assertEquals(SUBJECT, verifier().subjectRequired(token(KEY_PAIR, ISSUER, SUBJECT, null, inTenMinutes())));
  }

  @Test
  @DisplayName("A refresh token is not accepted")
  void shouldRejectARefreshTokenFromAVerifierMadeFromProperties()
  {
    AccessTokenVerifier verifier = verifier();

    assertRejected(() -> verifier.subject(token(KEY_PAIR, ISSUER, SUBJECT, "refresh", inTenMinutes())));
    assertRejected(() -> verifier.claims(token(KEY_PAIR, ISSUER, SUBJECT, 1, inTenMinutes())));
  }

  @Test
  @DisplayName("A token for another audience is not accepted")
  void shouldRejectATokenForAnotherAudience()
  {
    AccessTokenVerifier verifier = verifier(List.of(API, MCP), null, null);

    assertRejected(() -> verifier.subject(tokenBuilder().audience().add("https://elsewhere.test").and().compact()));
    assertRejected(() -> verifier.claims(tokenBuilder().compact()));
  }

  @Test
  void shouldAcceptATokenForAnyAcceptedAudience()
  {
    AccessTokenVerifier verifier = verifier(List.of(API, MCP), null, null);

    assertEquals(SUBJECT, verifier.subjectRequired(tokenBuilder().audience().single(MCP).compact()));
    assertEquals(SUBJECT, verifier.subjectRequired(tokenBuilder().audience().add("https://elsewhere.test").add(API).and().compact()));
  }

  @Test
  @DisplayName("No audiences configured, none checked")
  void shouldNotCheckTheAudienceWhenNoneAreConfigured()
  {
    AccessTokenVerifier verifier = verifier();

    assertEquals(SUBJECT, verifier.subjectRequired(tokenBuilder().compact()));
    assertEquals(SUBJECT, verifier.subjectRequired(tokenBuilder().audience().single("https://elsewhere.test").compact()));
  }

  @Test
  void shouldRejectAMalformedAudience()
  {
    String exp = String.valueOf(inTenMinutes().getEpochSecond());

    assertRejected(() -> verifier(List.of(API), null, null).subject(signed("{\"iss\":\"tn\",\"sub\":\"" + SUBJECT + "\",\"exp\":" + exp + ",\"aud\":1}")));
    assertRejected(() -> verifier().claims(signed("{\"iss\":\"tn\",\"sub\":\"" + SUBJECT + "\",\"exp\":" + exp + ",\"aud\":[1]}")));
  }

  @Test
  @DisplayName("Scopes from a string")
  void shouldReadScopesFromAString()
  {
    AccessTokenClaims claims = verifier().claims(tokenBuilder().claim("scope", " spots:read  posts:write ").compact());

    assertEquals(List.of("spots:read", "posts:write"), claims.scopes());
    assertTrue(claims.hasScope("posts:write"));
    assertFalse(claims.hasScope("posts"));
    assertEquals(List.of(), verifier().claims(tokenBuilder().claim("scope", " ").compact()).scopes());
  }

  @Test
  @DisplayName("Scopes from a list")
  void shouldReadScopesFromAList()
  {
    assertEquals(List.of("spots:read"), verifier().claims(tokenBuilder().claim("scp", List.of("spots:read")).compact()).scopes());
  }

  @Test
  void shouldReadScopesFromScopeBeforeScp()
  {
    assertEquals(List.of("spots:read"), verifier().claims(tokenBuilder().claim("scope", "spots:read").claim("scp", List.of("posts:write")).compact()).scopes());
  }

  @Test
  void shouldRejectMalformedScopes()
  {
    AccessTokenVerifier verifier = verifier();

    assertRejected(() -> verifier.claims(tokenBuilder().claim("scope", List.of("spots:read")).compact()));
    assertRejected(() -> verifier.claims(tokenBuilder().claim("scp", "spots:read").compact()));
    assertRejected(() -> verifier.claims(tokenBuilder().claim("scp", List.of(1)).compact()));
  }

  @Test
  @DisplayName("The client from azp")
  void shouldReadTheClientFromAzp()
  {
    assertEquals(Optional.of("abc"), verifier().claims(tokenBuilder().claim("azp", "abc").claim("cid", "def").compact()).clientId());
  }

  @Test
  void shouldReadTheClientFromClientIdFirstAndCidLast()
  {
    AccessTokenVerifier verifier = verifier();

    assertEquals(Optional.of("https://client.test/metadata.json"), verifier.claims(tokenBuilder().claim("client_id", "https://client.test/metadata.json").claim("azp", "abc").compact()).clientId());
    assertEquals(Optional.of("def"), verifier.claims(tokenBuilder().claim("cid", "def").compact()).clientId());
  }

  @Test
  void shouldRejectAClientIdThatIsNotAString()
  {
    assertRejected(() -> verifier().claims(tokenBuilder().claim("client_id", 1).compact()));
  }

  @Test
  @DisplayName("A token from a project's own sign-in")
  void shouldReadNoScopesAndNoClientFromAMembersOwnToken()
  {
    String token = token(KEY_PAIR, ISSUER, SUBJECT, ACCESS, inTenMinutes(), List.of("support"));

    assertEquals(new AccessTokenClaims(SUBJECT, List.of("support"), List.of(), null, List.of()), accessTokenVerifier.claims(token));
  }

  @Test
  @DisplayName("Roles from another claim")
  void shouldReadRolesFromAnotherClaim()
  {
    AccessTokenVerifier verifier = verifier(List.of(), null, "https://example.test/roles");
    String token = tokenBuilder().claim("https://example.test/roles", List.of("moderator")).claim("roles", List.of("support")).compact();

    assertEquals(List.of("moderator"), verifier.roles(token));
    assertEquals(List.of("moderator"), verifier.claims(token).roles());
    assertTrue(verifier.hasRole(token, "moderator"));
    assertFalse(verifier.hasRole(token, "support"));
  }

  @Test
  void shouldReadTheMemberFromAnotherClaimAndPutItInTheRequestsBaggage()
  {
    AccessTokenVerifier verifier = verifier(List.of(), MEMBER_CLAIM, null);
    String token = tokenBuilder().subject("auth0|5f7c8ec7c33c6c004bbafe82").claim(MEMBER_CLAIM, SUBJECT).compact();
    List<String> baggage = inRequestWithBaggage();

    try
    {
      assertEquals(Optional.of(SUBJECT), verifier.subject(token));
      assertEquals(Optional.of(SUBJECT), verifier.claims(token).member());
    }
    finally
    {
      RequestContextHolder.resetRequestAttributes();
    }

    assertEquals(List.of("user.id=" + SUBJECT, "user.id=" + SUBJECT), baggage);
    assertEquals(Optional.empty(), verifier.subject(tokenBuilder().compact()));
    assertEquals(Optional.empty(), verifier.subject(tokenBuilder().claim(MEMBER_CLAIM, " ").compact()));
  }

  @Test
  void shouldRejectAMemberThatIsNotAString()
  {
    assertRejected(() -> verifier(List.of(), MEMBER_CLAIM, null).subject(tokenBuilder().claim(MEMBER_CLAIM, 1).compact()));
  }

  @Test
  void shouldReadAnAuth0ShapedToken()
  {
    String issuer = "https://tenant.eu.auth0.com/";
    AccessTokenVerifier verifier = AccessTokenVerifier.of(new AccessTokenVerifierProperties(issuer, null, PUBLIC_KEY, List.of(API), MEMBER_CLAIM, "permissions"));
    String token = Jwts.builder()
      .issuer(issuer)
      .subject("google-oauth2|103547991597142817347")
      .audience().add(API).add(issuer + "userinfo").and()
      .claim("azp", "VHeQnn5yT2QA5e2lfH9rcS")
      .claim("scope", "openid spots:read posts:write")
      .claim("permissions", List.of("support"))
      .claim(MEMBER_CLAIM, SUBJECT)
      .expiration(Date.from(inTenMinutes()))
      .signWith(KEY_PAIR.getPrivate())
      .compact();

    assertEquals(
      new AccessTokenClaims(SUBJECT, List.of("support"), List.of("openid", "spots:read", "posts:write"), "VHeQnn5yT2QA5e2lfH9rcS", List.of(API, issuer + "userinfo")),
      verifier.claims(token)
    );
  }

  @Test
  void shouldReadAnOktaShapedToken()
  {
    String issuer = "https://tenant.okta.com/oauth2/default";
    AccessTokenVerifier verifier = AccessTokenVerifier.of(new AccessTokenVerifierProperties(issuer, null, PUBLIC_KEY, List.of(API), MEMBER_CLAIM, "groups"));
    String token = Jwts.builder()
      .issuer(issuer)
      .subject("member@example.test")
      .audience().single(API)
      .claim("cid", "0oa1b2c3d4e5f6g7h8i9")
      .claim("uid", "00u1b2c3d4e5f6g7h8i9")
      .claim("scp", List.of("spots:read"))
      .claim("groups", List.of("Everyone"))
      .claim(MEMBER_CLAIM, SUBJECT)
      .claim("ver", 1)
      .expiration(Date.from(inTenMinutes()))
      .signWith(KEY_PAIR.getPrivate())
      .compact();

    assertEquals(new AccessTokenClaims(SUBJECT, List.of("Everyone"), List.of("spots:read"), "0oa1b2c3d4e5f6g7h8i9", List.of(API)), verifier.claims(token));
  }

  @Test
  void shouldReadAClientTokenFromTnAuthService()
  {
    String token = tokenBuilder()
      .audience().single(MCP)
      .claim("token_use", ACCESS)
      .claim("client_id", "https://client.test/metadata.json")
      .claim("scope", "spots:read")
      .compact();

    assertEquals(
      new AccessTokenClaims(SUBJECT, List.of(), List.of("spots:read"), "https://client.test/metadata.json", List.of(MCP)),
      verifier(List.of(API, MCP), null, null).claims(token)
    );
  }

  private AccessTokenVerifier verifier()
  {
    return verifier(List.of(), null, null);
  }

  private AccessTokenVerifier verifier(List<String> audiences, String memberClaim, String rolesClaim)
  {
    return AccessTokenVerifier.of(properties(PUBLIC_KEY, audiences, memberClaim, rolesClaim));
  }

  private AccessTokenVerifierProperties properties(String publicKey, List<String> audiences, String memberClaim, String rolesClaim)
  {
    return new AccessTokenVerifierProperties(ISSUER, null, publicKey, audiences, memberClaim, rolesClaim);
  }

  /**
   * A token with {@code payload}, signed with the key, for claims the token builder won't write.
   */
  private String signed(String payload) throws GeneralSecurityException
  {
    Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
    String content = encoder.encodeToString("{\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8)) + "." + encoder.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    Signature signature = Signature.getInstance("SHA256withRSA");
    signature.initSign(KEY_PAIR.getPrivate());
    signature.update(content.getBytes(StandardCharsets.US_ASCII));

    return content + "." + encoder.encodeToString(signature.sign());
  }

  private JwtBuilder tokenBuilder()
  {
    return Jwts.builder().issuer(ISSUER).subject(SUBJECT).expiration(Date.from(inTenMinutes())).signWith(KEY_PAIR.getPrivate());
  }

  private List<String> inRequestWithBaggage()
  {
    List<String> baggage = new ArrayList<>();
    BiConsumer<String, String> requestBaggage = (name, value) -> baggage.add(name + "=" + value);
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setAttribute(RequestBaggage.class.getName(), requestBaggage);
    RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

    return baggage;
  }

  private void assertRejected(String token)
  {
    assertRejected(() -> accessTokenVerifier.subject(token));
    assertRejected(() -> accessTokenVerifier.subjectRequired(token));
  }

  private void assertRejected(Executable verification)
  {
    assertNull(assertThrows(InvalidAccessTokenException.class, verification).getCause());
  }

  private Instant inTenMinutes()
  {
    return Instant.now().plus(10, ChronoUnit.MINUTES);
  }

  private String token(KeyPair keyPair, String issuer, String subject, Object tokenUse, Instant expiration)
  {
    return token(keyPair, issuer, subject, tokenUse, expiration, null);
  }

  private String token(KeyPair keyPair, String issuer, String subject, Object tokenUse, Instant expiration, Object roles)
  {
    return Jwts.builder()
      .subject(subject)
      .issuer(issuer)
      .claim("token_use", tokenUse)
      .claim("roles", roles)
      .expiration(Date.from(expiration))
      .signWith(keyPair.getPrivate())
      .compact();
  }
}
