package com.tn.service.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RemoteKeyLocatorTest
{
  private static final String ISSUER = "https://issuer.test";
  private static final String SUBJECT = "891661201065939929";
  private static final URI AUTHORIZATION_SERVER_METADATA = URI.create(ISSUER + "/.well-known/oauth-authorization-server");
  private static final URI OPENID_CONFIGURATION = URI.create(ISSUER + "/.well-known/openid-configuration");
  private static final URI JWKS_URI = URI.create(ISSUER + "/v1/keys");
  private static final Duration REFETCH_INTERVAL = RemoteKeyLocator.REFETCH_INTERVAL;
  private static final SigningKey KEY = new SigningKey("key-1");
  private static final SigningKey ROTATED_KEY = new SigningKey("key-2");

  private final FakeDocuments documents = new FakeDocuments();
  private final MutableClock clock = new MutableClock();

  @Test
  @DisplayName("A verifier from the issuer's metadata")
  void shouldVerifyWithTheKeySetTheIssuersMetadataNames()
  {
    documents.put(AUTHORIZATION_SERVER_METADATA, metadata(ISSUER, JWKS_URI.toString()));
    documents.put(JWKS_URI, SigningKey.jwks(KEY));

    assertEquals(SUBJECT, verifier().subjectRequired(token(KEY)));
    assertEquals(List.of(AUTHORIZATION_SERVER_METADATA, JWKS_URI), documents.fetched);
  }

  @Test
  void shouldFallBackToTheOpenIdConfiguration()
  {
    documents.put(OPENID_CONFIGURATION, metadata(ISSUER, JWKS_URI.toString()));
    documents.put(JWKS_URI, SigningKey.jwks(KEY));

    assertEquals(SUBJECT, verifier().subjectRequired(token(KEY)));
    assertEquals(List.of(AUTHORIZATION_SERVER_METADATA, OPENID_CONFIGURATION, JWKS_URI), documents.fetched);
  }

  @Test
  void shouldFindTheMetadataOfAnIssuerEndingInASlash()
  {
    String issuer = ISSUER + "/";
    documents.put(AUTHORIZATION_SERVER_METADATA, metadata(issuer, JWKS_URI.toString()));
    documents.put(JWKS_URI, SigningKey.jwks(KEY));

    assertEquals(SUBJECT, verifier(issuer).subjectRequired(KEY.token(issuer, SUBJECT).compact()));
  }

  @Test
  void shouldNotDiscoverKeysWhenAJwksUriIsGiven()
  {
    documents.put(JWKS_URI, SigningKey.jwks(KEY));

    assertEquals(SUBJECT, verifier(JWKS_URI).subjectRequired(token(KEY)));
    assertEquals(List.of(JWKS_URI), documents.fetched);
  }

  @Test
  void shouldRefuseTheMetadataOfAnotherIssuer()
  {
    documents.put(AUTHORIZATION_SERVER_METADATA, metadata("https://someone-else.test", JWKS_URI.toString()));
    documents.put(OPENID_CONFIGURATION, metadata("https://someone-else.test", JWKS_URI.toString()));
    documents.put(JWKS_URI, SigningKey.jwks(KEY));

    assertRejected(verifier(), token(KEY));
  }

  @Test
  void shouldRefuseMetadataWithoutAValidJwksUri()
  {
    documents.put(AUTHORIZATION_SERVER_METADATA, "{\"issuer\":\"" + ISSUER + "\"}");
    documents.put(OPENID_CONFIGURATION, metadata(ISSUER, "not a uri"));

    assertRejected(verifier(), token(KEY));
  }

  @Test
  void shouldRefuseMetadataThatIsNotJson()
  {
    documents.put(AUTHORIZATION_SERVER_METADATA, "not json");
    documents.put(OPENID_CONFIGURATION, "[]");

    assertRejected(verifier(), token(KEY));
  }

  @Test
  void shouldRefuseAKeySetThatIsNotJson()
  {
    documents.put(JWKS_URI, "not json");

    assertRejected(verifier(JWKS_URI), token(KEY));
  }

  @Test
  @DisplayName("A rotated key is picked up")
  void shouldPickUpARotatedKey()
  {
    documents.put(JWKS_URI, SigningKey.jwks(KEY));
    AccessTokenVerifier verifier = verifier(JWKS_URI);
    assertEquals(SUBJECT, verifier.subjectRequired(token(KEY)));

    documents.put(JWKS_URI, SigningKey.jwks(KEY, ROTATED_KEY));
    clock.advance(REFETCH_INTERVAL);

    assertEquals(SUBJECT, verifier.subjectRequired(token(ROTATED_KEY)));
    assertEquals(SUBJECT, verifier.subjectRequired(token(KEY)));
  }

  @Test
  void shouldNotFetchTheKeySetAgainForAKnownKey()
  {
    documents.put(JWKS_URI, SigningKey.jwks(KEY));
    AccessTokenVerifier verifier = verifier(JWKS_URI);

    verifier.subjectRequired(token(KEY));
    clock.advance(REFETCH_INTERVAL);
    verifier.subjectRequired(token(KEY));

    assertEquals(List.of(JWKS_URI), documents.fetched);
  }

  @Test
  void shouldFetchTheKeySetAtMostEveryThirtySecondsForUnknownKeys()
  {
    documents.put(JWKS_URI, SigningKey.jwks(KEY));
    AccessTokenVerifier verifier = verifier(JWKS_URI);
    verifier.subjectRequired(token(KEY));

    documents.put(JWKS_URI, SigningKey.jwks(KEY, ROTATED_KEY));
    clock.advance(REFETCH_INTERVAL.minusSeconds(1));
    for (int i = 0; i < 10; i++) assertRejected(verifier, token(new SigningKey("unknown-" + i)));
    assertRejected(verifier, token(ROTATED_KEY));

    assertEquals(List.of(JWKS_URI), documents.fetched);

    clock.advance(Duration.ofSeconds(1));

    assertEquals(SUBJECT, verifier.subjectRequired(token(ROTATED_KEY)));
    assertEquals(List.of(JWKS_URI, JWKS_URI), documents.fetched);
  }

  @Test
  void shouldFetchAnAgingKeySetAgainAndDropAWithdrawnKey()
  {
    documents.put(JWKS_URI, SigningKey.jwks(KEY, ROTATED_KEY));
    AccessTokenVerifier verifier = verifier(JWKS_URI);
    verifier.subjectRequired(token(KEY));

    documents.put(JWKS_URI, SigningKey.jwks(ROTATED_KEY));
    clock.advance(RemoteKeyLocator.MAX_AGE.plusSeconds(1));

    assertRejected(verifier, token(KEY));
    assertEquals(SUBJECT, verifier.subjectRequired(token(ROTATED_KEY)));
  }

  @Test
  void shouldKeepTheKeySetItHoldsWhenAFetchFails()
  {
    documents.put(JWKS_URI, SigningKey.jwks(KEY));
    AccessTokenVerifier verifier = verifier(JWKS_URI);
    verifier.subjectRequired(token(KEY));

    documents.remove(JWKS_URI);
    clock.advance(RemoteKeyLocator.MAX_AGE.plusSeconds(1));

    assertEquals(SUBJECT, verifier.subjectRequired(token(KEY)));
    assertEquals(List.of(JWKS_URI, JWKS_URI), documents.fetched);
  }

  @Test
  void shouldRefuseTokensUntilTheIssuerCanBeReached()
  {
    AccessTokenVerifier verifier = verifier();

    assertRejected(verifier, token(KEY));

    documents.put(AUTHORIZATION_SERVER_METADATA, metadata(ISSUER, JWKS_URI.toString()));
    documents.put(JWKS_URI, SigningKey.jwks(KEY));

    assertRejected(verifier, token(KEY));

    clock.advance(REFETCH_INTERVAL);

    assertEquals(SUBJECT, verifier.subjectRequired(token(KEY)));
  }

  @Test
  void shouldUseTheOnlyKeyForATokenNamingNone()
  {
    documents.put(JWKS_URI, SigningKey.jwks(KEY));

    assertEquals(SUBJECT, verifier(JWKS_URI).subjectRequired(token(new SigningKey(null), KEY)));
  }

  @Test
  void shouldRefuseATokenNamingNoKeyWhenThereAreSeveral()
  {
    documents.put(JWKS_URI, SigningKey.jwks(KEY, ROTATED_KEY));

    assertRejected(verifier(JWKS_URI), token(new SigningKey(null), KEY));
  }

  @Test
  void shouldUseOnlySigningKeys()
  {
    SigningKey signing = new SigningKey("signing", "sig");
    SigningKey encryption = new SigningKey("encryption", "enc");
    documents.put(JWKS_URI, SigningKey.jwks(signing, encryption));
    AccessTokenVerifier verifier = verifier(JWKS_URI);

    assertEquals(SUBJECT, verifier.subjectRequired(token(signing)));
    assertRejected(verifier, token(encryption));
  }

  @Test
  void shouldRefuseATokenSignedByAnotherKeyWithAKnownId()
  {
    documents.put(JWKS_URI, SigningKey.jwks(KEY));

    assertRejected(verifier(JWKS_URI), token(new SigningKey(KEY.keyId())));
  }

  private AccessTokenVerifier verifier()
  {
    return verifier(ISSUER);
  }

  private AccessTokenVerifier verifier(String issuer)
  {
    return AccessTokenVerifier.of(new AccessTokenVerifierProperties(issuer, null, null, null, null, null), documents, clock);
  }

  private AccessTokenVerifier verifier(URI jwksUri)
  {
    return AccessTokenVerifier.of(new AccessTokenVerifierProperties(ISSUER, jwksUri, null, null, null, null), documents, clock);
  }

  private static String token(SigningKey key)
  {
    return key.token(ISSUER, SUBJECT).compact();
  }

  /**
   * A token whose header is {@code header}'s, signed with {@code signer}'s key.
   */
  private static String token(SigningKey header, SigningKey signer)
  {
    return header.token(ISSUER, SUBJECT).signWith(signer.keyPair().getPrivate()).compact();
  }

  private static String metadata(String issuer, String jwksUri)
  {
    return "{\"issuer\":\"" + issuer + "\",\"jwks_uri\":\"" + jwksUri + "\"}";
  }

  private static void assertRejected(AccessTokenVerifier verifier, String token)
  {
    assertThrows(InvalidAccessTokenException.class, () -> verifier.subject(token));
  }

  private static class FakeDocuments implements Documents
  {
    private final Map<URI, String> documents = new HashMap<>();
    private final List<URI> fetched = new ArrayList<>();

    void put(URI uri, String document)
    {
      documents.put(uri, document);
    }

    void remove(URI uri)
    {
      documents.remove(uri);
    }

    @Override
    public String get(URI uri) throws IOException
    {
      fetched.add(uri);
      if (!documents.containsKey(uri)) throw new IOException("Not found: " + uri);

      return documents.get(uri);
    }
  }
}
