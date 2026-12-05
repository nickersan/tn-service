package com.tn.service.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.URI;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class AccessTokenVerifierPropertiesTest
{
  @Test
  void shouldDefaultTheClaimsAndAudiences()
  {
    AccessTokenVerifierProperties properties = new AccessTokenVerifierProperties("https://issuer.test", null, " ", null, " ", null);

    assertNull(properties.publicKey());
    assertEquals(List.of(), properties.audiences());
    assertEquals("sub", properties.memberClaim());
    assertEquals("roles", properties.rolesClaim());
  }

  @Test
  void shouldBindFromItsPrefix()
  {
    Binder binder = new Binder(new MapConfigurationPropertySource(Map.of(
      "tn.access-token.issuer", "https://issuer.test",
      "tn.access-token.jwks-uri", "http://auth-service/v1/keys",
      "tn.access-token.audiences", "https://api.example.test,https://mcp.example.test",
      "tn.access-token.member-claim", "https://example.test/member_id",
      "tn.access-token.roles-claim", "permissions"
    )));

    assertEquals(
      new AccessTokenVerifierProperties(
        "https://issuer.test",
        URI.create("http://auth-service/v1/keys"),
        null,
        List.of("https://api.example.test", "https://mcp.example.test"),
        "https://example.test/member_id",
        "permissions"
      ),
      binder.bind(AccessTokenVerifierProperties.PREFIX, AccessTokenVerifierProperties.class).get()
    );
  }

  @Test
  void shouldBindDefaultsFromAnIssuerAlone()
  {
    Binder binder = new Binder(new MapConfigurationPropertySource(Map.of("tn.access-token.issuer", "https://issuer.test")));

    assertEquals(
      new AccessTokenVerifierProperties("https://issuer.test", null, null, List.of(), "sub", "roles"),
      binder.bind(AccessTokenVerifierProperties.PREFIX, AccessTokenVerifierProperties.class).get()
    );
  }
}
