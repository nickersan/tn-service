package com.tn.service.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Verifies tokens against an issuer served over HTTP: its metadata and its key set.
 */
class AccessTokenVerifierIntegrationTest
{
  private static final String SUBJECT = "891661201065939929";
  private static final String AUDIENCE = "https://api.example.test";
  private static final SigningKey KEY = new SigningKey("key-1");
  private static final SigningKey ROTATED_KEY = new SigningKey("key-2");
  private static final Map<String, String> DOCUMENTS = new ConcurrentHashMap<>();

  private static HttpServer issuerServer;
  private static String issuer;

  @BeforeAll
  static void startIssuer() throws IOException
  {
    issuerServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    issuerServer.createContext(
      "/",
      exchange ->
      {
        String document = DOCUMENTS.get(exchange.getRequestURI().getPath());
        byte[] body = (document == null ? "{}" : document).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(document == null ? 404 : 200, body.length);
        try (OutputStream responseBody = exchange.getResponseBody())
        {
          responseBody.write(body);
        }
      }
    );
    issuerServer.start();
    issuer = "http://localhost:" + issuerServer.getAddress().getPort() + "/issuer";
  }

  @AfterAll
  static void stopIssuer()
  {
    issuerServer.stop(0);
  }

  @BeforeEach
  void publishKeys()
  {
    DOCUMENTS.clear();
    DOCUMENTS.put("/issuer/.well-known/oauth-authorization-server", "{\"issuer\":\"" + issuer + "\",\"jwks_uri\":\"" + issuer + "/v1/keys\"}");
    DOCUMENTS.put("/issuer/v1/keys", SigningKey.jwks(KEY));
  }

  @Test
  @DisplayName("A verifier from the issuer's metadata")
  void shouldVerifyWithTheKeySetTheIssuersMetadataNames()
  {
    AccessTokenVerifier verifier = AccessTokenVerifier.of(new AccessTokenVerifierProperties(issuer, null, null, List.of(AUDIENCE), null, null));

    AccessTokenClaims claims = verifier.claims(KEY.token(issuer, SUBJECT).audience().single(AUDIENCE).claim("scope", "spots:read").compact());

    assertEquals(new AccessTokenClaims(SUBJECT, List.of(), List.of("spots:read"), null, List.of(AUDIENCE)), claims);
  }

  @Test
  void shouldVerifyWithTheKeySetAtTheJwksUri()
  {
    DOCUMENTS.remove("/issuer/.well-known/oauth-authorization-server");
    AccessTokenVerifier verifier = AccessTokenVerifier.of(new AccessTokenVerifierProperties(issuer, URI.create(issuer + "/v1/keys"), null, null, null, null));

    assertEquals(SUBJECT, verifier.subjectRequired(KEY.token(issuer, SUBJECT).compact()));
  }

  @Test
  @DisplayName("A rotated key is picked up")
  void shouldPickUpARotatedKey()
  {
    MutableClock clock = new MutableClock();
    AccessTokenVerifier verifier = AccessTokenVerifier.of(new AccessTokenVerifierProperties(issuer, null, null, null, null, null), new HttpDocuments(), clock);
    assertEquals(SUBJECT, verifier.subjectRequired(KEY.token(issuer, SUBJECT).compact()));

    DOCUMENTS.put("/issuer/v1/keys", SigningKey.jwks(KEY, ROTATED_KEY));
    clock.advance(RemoteKeyLocator.REFETCH_INTERVAL);

    assertEquals(SUBJECT, verifier.subjectRequired(ROTATED_KEY.token(issuer, SUBJECT).compact()));
  }

  @Test
  void shouldRefuseTokensWhenTheIssuerPublishesNoKeys()
  {
    DOCUMENTS.clear();
    AccessTokenVerifier verifier = AccessTokenVerifier.of(new AccessTokenVerifierProperties(issuer, null, null, null, null, null));

    assertThrows(InvalidAccessTokenException.class, () -> verifier.subject(KEY.token(issuer, SUBJECT).compact()));
  }

  @Test
  void shouldFetchADocument() throws IOException
  {
    assertEquals(SigningKey.jwks(KEY), new HttpDocuments().get(URI.create(issuer + "/v1/keys")));
  }

  @Test
  void shouldNotFetchAMissingDocument()
  {
    assertThrows(IOException.class, () -> new HttpDocuments().get(URI.create(issuer + "/missing")));
  }

  @Test
  void shouldStopFetchingWhenInterrupted()
  {
    Thread.currentThread().interrupt();
    try
    {
      assertThrows(IOException.class, () -> new HttpDocuments().get(URI.create(issuer + "/v1/keys")));
      assertTrue(Thread.currentThread().isInterrupted());
    }
    finally
    {
      Thread.interrupted();
    }
  }
}
