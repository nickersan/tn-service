package com.tn.service.security;

import static net.logstash.logback.argument.StructuredArguments.kv;

import java.io.IOException;
import java.net.URI;
import java.security.Key;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import io.jsonwebtoken.JwsHeader;
import io.jsonwebtoken.LocatorAdapter;
import io.jsonwebtoken.UnsupportedJwtException;
import io.jsonwebtoken.security.Jwk;
import io.jsonwebtoken.security.Jwks;
import io.jsonwebtoken.security.PublicJwk;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Finds a token's key in the issuer's published key set, by the token's {@code kid}. The set is fetched when first needed, again when a
 * token names a key it doesn't hold or the set is {@link #MAX_AGE} old, and never more often than every {@link #REFETCH_INTERVAL}, so a
 * flood of unknown {@code kid}s can't hammer the issuer. A failed fetch keeps the set already held.
 * <p>
 * Without a {@code jwks_uri}, the set is the one the issuer's metadata names, found the first time the keys are fetched rather than when
 * the verifier is made, so a service starts while its issuer is unreachable, refusing tokens until it isn't.
 */
@Slf4j
class RemoteKeyLocator extends LocatorAdapter<Key>
{
  static final Duration REFETCH_INTERVAL = Duration.ofSeconds(30);
  static final Duration MAX_AGE = Duration.ofMinutes(5);
  static final List<String> METADATA_PATHS = List.of("/.well-known/oauth-authorization-server", "/.well-known/openid-configuration");

  private static final String FIELD_ISSUER = "issuer";
  private static final String FIELD_JWKS_URI = "jwks_uri";
  private static final String FIELD_REASON = "reason";
  private static final String USE_SIGNATURE = "sig";
  private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();
  private static final TypeReference<Map<String, Object>> METADATA = new TypeReference<>() {};

  private final String issuer;
  private final Documents documents;
  private final Clock clock;
  private volatile KeySet keySet = KeySet.NONE;
  private URI jwksUri;
  private Instant lastFetch;

  RemoteKeyLocator(String issuer, URI jwksUri, Documents documents, Clock clock)
  {
    this.issuer = issuer;
    this.jwksUri = jwksUri;
    this.documents = documents;
    this.clock = clock;
  }

  @Override
  protected Key locate(JwsHeader header)
  {
    KeySet seen = keySet;
    Key key = seen.find(header.getKeyId());
    if (key == null || seen.isOlderThan(MAX_AGE, clock.instant())) key = refreshed().find(header.getKeyId());
    if (key == null) throw new UnsupportedJwtException("Unknown key: " + header.getKeyId());

    return key;
  }

  /**
   * A set another thread has just fetched is not fetched again, as its fetch is less than {@link #REFETCH_INTERVAL} ago.
   */
  private synchronized KeySet refreshed()
  {
    if (!mayFetch()) return keySet;

    lastFetch = clock.instant();
    try
    {
      keySet = new KeySet(fetchKeys(), lastFetch);
    }
    catch (IOException | RuntimeException e)
    {
      log.warn("Could not fetch the issuer's keys {} {}", kv(FIELD_ISSUER, issuer), kv(FIELD_REASON, e.getMessage()));
    }

    return keySet;
  }

  private boolean mayFetch()
  {
    return lastFetch == null || !clock.instant().isBefore(lastFetch.plus(REFETCH_INTERVAL));
  }

  private List<PublicJwk<?>> fetchKeys() throws IOException
  {
    return Jwks.setParser().build().parse(documents.get(jwksUri())).getKeys().stream()
      .filter(PublicJwk.class::isInstance)
      .<PublicJwk<?>>map(PublicJwk.class::cast)
      .filter(jwk -> jwk.getPublicKeyUse() == null || USE_SIGNATURE.equals(jwk.getPublicKeyUse()))
      .toList();
  }

  private URI jwksUri() throws IOException
  {
    if (jwksUri == null) jwksUri = discoverJwksUri();

    return jwksUri;
  }

  private URI discoverJwksUri() throws IOException
  {
    IOException failure = null;
    for (String path : METADATA_PATHS)
    {
      try
      {
        return jwksUri(metadata(URI.create(issuer.replaceAll("/+$", "") + path)));
      }
      catch (IOException e)
      {
        failure = e;
      }
    }

    throw failure;
  }

  private Map<String, Object> metadata(URI uri) throws IOException
  {
    try
    {
      Map<String, Object> metadata = JSON_MAPPER.readValue(documents.get(uri), METADATA);
      if (!issuer.equals(metadata.get(FIELD_ISSUER))) throw new IOException("Metadata of another issuer: " + uri);

      return metadata;
    }
    catch (JacksonException e)
    {
      throw new IOException("Metadata is not a JSON object: " + uri);
    }
  }

  private URI jwksUri(Map<String, Object> metadata) throws IOException
  {
    if (!(metadata.get(FIELD_JWKS_URI) instanceof String jwksUri)) throw new IOException("Metadata has no jwks_uri: " + issuer);

    try
    {
      return URI.create(jwksUri);
    }
    catch (IllegalArgumentException e)
    {
      throw new IOException("Metadata has an invalid jwks_uri: " + jwksUri);
    }
  }

  private record KeySet(List<PublicJwk<?>> keys, Instant fetchedAt)
  {
    static final KeySet NONE = new KeySet(List.of(), Instant.EPOCH);

    Key find(String keyId)
    {
      if (keyId == null) return keys.size() == 1 ? keys.getFirst().toKey() : null;

      return keys.stream().filter(jwk -> keyId.equals(jwk.getId())).findFirst().map(Jwk::toKey).orElse(null);
    }

    boolean isOlderThan(Duration age, Instant now)
    {
      return fetchedAt.plus(age).isBefore(now);
    }
  }
}
