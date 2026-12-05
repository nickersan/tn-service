package com.tn.service.security;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.JwtParserBuilder;
import io.jsonwebtoken.Jwts;

import com.tn.service.logging.RequestBaggage;

/**
 * Verifies an access token: its signature against the issuer's key, its expiry and issuer and, where a service accepts only some
 * audiences, that its {@code aud} holds one of them. A {@code token_use} other than {@code access} is never accepted, so a tn-auth-service
 * refresh token is never taken for an access token.
 * <p>
 * Made from a key and an issuer, it is tn-auth-service's verifier, and a token must have a {@code token_use} of {@code access}. Made
 * {@link #of(AccessTokenVerifierProperties) from properties}, it verifies the tokens of any standard authorization server, and a token
 * without a {@code token_use}, as a hosted provider issues, is judged by the other checks alone.
 * <p>
 * A token it accepts while a request is handled puts the token's member on the request's later log lines, and those of the services it
 * calls, as {@code user.id} ({@link RequestBaggage#USER_ID}). That is for logs only: the acting user is the member this verifier returns.
 */
public class AccessTokenVerifier
{
  private static final String KEY_ALGORITHM = "RSA";
  private static final String CLAIM_TOKEN_USE = "token_use";
  private static final String CLAIM_SCOPE = "scope";
  private static final String CLAIM_SCP = "scp";
  private static final List<String> CLAIMS_CLIENT_ID = List.of("client_id", "azp", "cid");
  private static final String TOKEN_USE_ACCESS = "access";

  private final JwtParser jwtParser;
  private final boolean tokenUseRequired;
  private final List<String> audiences;
  private final String memberClaim;
  private final String rolesClaim;

  public AccessTokenVerifier(PublicKey publicKey, String issuer)
  {
    this(
      Jwts.parser().verifyWith(publicKey),
      issuer,
      true,
      List.of(),
      AccessTokenVerifierProperties.DEFAULT_MEMBER_CLAIM,
      AccessTokenVerifierProperties.DEFAULT_ROLES_CLAIM
    );
  }

  /**
   * @param publicKey tn-auth-service's RSA public key, base64 X.509 - whitespace is ignored, so a PEM body can be pasted in
   */
  public AccessTokenVerifier(String publicKey, String issuer) throws NoSuchAlgorithmException, InvalidKeySpecException
  {
    this(publicKey(publicKey), issuer);
  }

  private AccessTokenVerifier(JwtParserBuilder jwtParserBuilder, String issuer, boolean tokenUseRequired, List<String> audiences, String memberClaim, String rolesClaim)
  {
    this.jwtParser = jwtParserBuilder.requireIssuer(issuer).build();
    this.tokenUseRequired = tokenUseRequired;
    this.audiences = audiences;
    this.memberClaim = memberClaim;
    this.rolesClaim = rolesClaim;
  }

  /**
   * A verifier for the tokens of the issuer {@code properties} name, its keys the public key given, else the key set at the JWKS URI,
   * else the key set the issuer's metadata names. Neither the metadata nor the key set is fetched until a token needs them.
   */
  public static AccessTokenVerifier of(AccessTokenVerifierProperties properties) throws IllegalArgumentException
  {
    return of(properties, new HttpDocuments(), Clock.systemUTC());
  }

  static AccessTokenVerifier of(AccessTokenVerifierProperties properties, Documents documents, Clock clock) throws IllegalArgumentException
  {
    if (properties.issuer() == null || properties.issuer().isBlank()) throw new IllegalArgumentException("No issuer: " + properties);
    if (properties.publicKey() != null && properties.jwksUri() != null) throw new IllegalArgumentException("Both a public key and a JWKS URI: " + properties.jwksUri());

    return new AccessTokenVerifier(
      properties.publicKey() != null
        ? Jwts.parser().verifyWith(validPublicKey(properties.publicKey()))
        : Jwts.parser().keyLocator(new RemoteKeyLocator(properties.issuer(), properties.jwksUri(), documents, clock)),
      properties.issuer(),
      false,
      properties.audiences(),
      properties.memberClaim(),
      properties.rolesClaim()
    );
  }

  /**
   * Everything a request needs from its token, from one verification.
   *
   * @param token the raw JWT, with no {@code Bearer } prefix
   * @throws InvalidAccessTokenException if the token is not a valid access token, or its member, roles, scopes, client id or audiences are
   *                                     malformed
   */
  public AccessTokenClaims claims(String token) throws InvalidAccessTokenException
  {
    Claims claims = accessTokenClaims(token);

    return new AccessTokenClaims(member(claims), roles(claims), scopes(claims), clientId(claims), audiences(claims));
  }

  /**
   * @param token the raw JWT, with no {@code Bearer } prefix
   * @return the token's member, from the configured claim ({@code sub} by default), or empty when the token has none
   */
  public Optional<String> subject(String token) throws InvalidAccessTokenException
  {
    return Optional.ofNullable(member(accessTokenClaims(token))).filter(member -> !member.isBlank());
  }

  /**
   * @param token the raw JWT, with no {@code Bearer } prefix
   * @return the token's member, from the configured claim ({@code sub} by default)
   */
  public String subjectRequired(String token) throws InvalidAccessTokenException
  {
    return subject(token).orElseThrow(() -> new InvalidAccessTokenException("no subject"));
  }

  /**
   * @param token the raw JWT, with no {@code Bearer } prefix
   * @return the roles in the token's roles claim ({@code roles} by default), in order; empty when it has none
   * @throws InvalidAccessTokenException if the token is not a valid access token, or its roles are not a list of strings
   */
  public List<String> roles(String token) throws InvalidAccessTokenException
  {
    return roles(accessTokenClaims(token));
  }

  /**
   * A role is a fact about the token's holder at sign-in and does not change for the life of the session, so it says who they were
   * then, not who they are now.
   *
   * @param token the raw JWT, with no {@code Bearer } prefix
   * @return whether the token's roles contain {@code role}
   * @throws InvalidAccessTokenException as for {@link #roles(String)}
   */
  public boolean hasRole(String token, String role) throws InvalidAccessTokenException
  {
    return roles(token).contains(role);
  }

  private static PublicKey publicKey(String publicKey) throws NoSuchAlgorithmException, InvalidKeySpecException
  {
    byte[] decoded = Base64.getDecoder().decode(publicKey.replaceAll("\\s+", ""));

    return KeyFactory.getInstance(KEY_ALGORITHM).generatePublic(new X509EncodedKeySpec(decoded));
  }

  private static PublicKey validPublicKey(String publicKey) throws IllegalArgumentException
  {
    try
    {
      return publicKey(publicKey);
    }
    catch (GeneralSecurityException e)
    {
      throw new IllegalArgumentException("Invalid public key", e);
    }
  }

  private Claims accessTokenClaims(String token) throws InvalidAccessTokenException
  {
    Claims claims = parsedClaims(token);
    checkTokenUse(claims);
    checkAudience(claims);

    RequestBaggage.put(RequestBaggage.USER_ID, member(claims));

    return claims;
  }

  private Claims parsedClaims(String token) throws InvalidAccessTokenException
  {
    if (token == null || token.isBlank()) throw new InvalidAccessTokenException("no token");

    try
    {
      return jwtParser.parseSignedClaims(token.trim()).getPayload();
    }
    catch (JwtException | IllegalArgumentException e)
    {
      throw new InvalidAccessTokenException("invalid or expired token");
    }
  }

  private void checkTokenUse(Claims claims) throws InvalidAccessTokenException
  {
    Object tokenUse = claims.get(CLAIM_TOKEN_USE);
    if (tokenUse == null && !tokenUseRequired) return;
    if (!TOKEN_USE_ACCESS.equals(tokenUse)) throw new InvalidAccessTokenException("not an access token");
  }

  private void checkAudience(Claims claims) throws InvalidAccessTokenException
  {
    if (audiences.isEmpty()) return;
    if (audiences(claims).stream().noneMatch(audiences::contains)) throw new InvalidAccessTokenException("not for this audience");
  }

  private String member(Claims claims) throws InvalidAccessTokenException
  {
    return string(claims, memberClaim);
  }

  private List<String> roles(Claims claims) throws InvalidAccessTokenException
  {
    return strings(claims, rolesClaim);
  }

  private List<String> scopes(Claims claims) throws InvalidAccessTokenException
  {
    String scope = string(claims, CLAIM_SCOPE);
    if (scope == null) return strings(claims, CLAIM_SCP);

    return Arrays.stream(scope.trim().split("\\s+")).filter(value -> !value.isEmpty()).toList();
  }

  private String clientId(Claims claims) throws InvalidAccessTokenException
  {
    for (String name : CLAIMS_CLIENT_ID)
    {
      String clientId = string(claims, name);
      if (clientId != null) return clientId;
    }

    return null;
  }

  /**
   * A malformed {@code aud} never gets here: the token is refused when it's parsed.
   */
  private List<String> audiences(Claims claims)
  {
    Set<String> audiences = claims.getAudience();

    return audiences == null ? List.of() : new ArrayList<>(audiences);
  }

  private String string(Claims claims, String name) throws InvalidAccessTokenException
  {
    Object value = claims.get(name);
    if (value != null && !(value instanceof String)) throw new InvalidAccessTokenException(name + " is not a string");

    return (String)value;
  }

  private List<String> strings(Claims claims, String name) throws InvalidAccessTokenException
  {
    Object value = claims.get(name);

    if (value == null) return List.of();
    if (!(value instanceof List<?> list) || !list.stream().allMatch(String.class::isInstance)) throw new InvalidAccessTokenException(name + " is not a list of strings");

    return list.stream().map(String.class::cast).toList();
  }
}
