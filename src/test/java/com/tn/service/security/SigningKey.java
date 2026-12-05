package com.tn.service.security;

import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Date;
import java.util.stream.Collectors;

import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Jwks;
import io.jsonwebtoken.security.RsaPublicJwkBuilder;

/**
 * An issuer's signing key, which signs tokens and is published in a key set.
 */
class SigningKey
{
  private final KeyPair keyPair = Jwts.SIG.RS256.keyPair().build();
  private final String keyId;
  private final String use;

  SigningKey(String keyId)
  {
    this(keyId, null);
  }

  SigningKey(String keyId, String use)
  {
    this.keyId = keyId;
    this.use = use;
  }

  static String jwks(SigningKey... keys)
  {
    return Arrays.stream(keys).map(SigningKey::jwk).collect(Collectors.joining(",", "{\"keys\":[", "]}"));
  }

  KeyPair keyPair()
  {
    return keyPair;
  }

  String keyId()
  {
    return keyId;
  }

  /**
   * An access token from {@code issuer}, for {@code subject}, signed with this key and naming it, unexpired.
   */
  JwtBuilder token(String issuer, String subject)
  {
    return Jwts.builder()
      .header().keyId(keyId).and()
      .issuer(issuer)
      .subject(subject)
      .expiration(Date.from(Instant.now().plus(10, ChronoUnit.MINUTES)))
      .signWith(keyPair.getPrivate());
  }

  private String jwk()
  {
    RsaPublicJwkBuilder jwk = Jwks.builder().key((RSAPublicKey)keyPair.getPublic()).id(keyId);
    if (use != null) jwk.publicKeyUse(use);

    return Jwks.json(jwk.build());
  }
}
