package com.tn.service.security;

import java.net.URI;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How a service verifies access tokens, for {@link AccessTokenVerifier#of(AccessTokenVerifierProperties)}. Nothing binds these unless a
 * service enables them itself, e.g. with {@code @EnableConfigurationProperties(AccessTokenVerifierProperties.class)}.
 * <p>
 * The keys are the {@code public-key} given, else the key set at {@code jwks-uri}, else the key set named by the issuer's metadata
 * ({@code <issuer>/.well-known/oauth-authorization-server}, then {@code <issuer>/.well-known/openid-configuration}).
 *
 * @param issuer      the {@code iss} every token must carry
 * @param jwksUri     where the issuer's key set is published
 * @param publicKey   a single RSA public key, base64 X.509 - whitespace is ignored, so a PEM body can be pasted in
 * @param audiences   the {@code aud} values accepted, a token's holding at least one of them; none checks no audience
 * @param memberClaim the claim holding the member a token is for, {@code sub} by default
 * @param rolesClaim  the claim holding a token's roles, {@code roles} by default
 */
@ConfigurationProperties(AccessTokenVerifierProperties.PREFIX)
public record AccessTokenVerifierProperties(String issuer, URI jwksUri, String publicKey, List<String> audiences, String memberClaim, String rolesClaim)
{
  public static final String PREFIX = "tn.access-token";

  static final String DEFAULT_MEMBER_CLAIM = "sub";
  static final String DEFAULT_ROLES_CLAIM = "roles";

  public AccessTokenVerifierProperties
  {
    publicKey = isBlank(publicKey) ? null : publicKey;
    audiences = audiences == null ? List.of() : List.copyOf(audiences);
    memberClaim = isBlank(memberClaim) ? DEFAULT_MEMBER_CLAIM : memberClaim;
    rolesClaim = isBlank(rolesClaim) ? DEFAULT_ROLES_CLAIM : rolesClaim;
  }

  private static boolean isBlank(String value)
  {
    return value == null || value.isBlank();
  }
}
