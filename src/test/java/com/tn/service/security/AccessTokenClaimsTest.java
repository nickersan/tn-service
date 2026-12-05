package com.tn.service.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

class AccessTokenClaimsTest
{
  private static final String MEMBER = "891661201065939929";

  @Test
  void shouldHoldWhatATokenSays()
  {
    AccessTokenClaims claims = new AccessTokenClaims(MEMBER, List.of("support"), List.of("spots:read"), "abc", List.of("https://api.example.test"));

    assertEquals(Optional.of(MEMBER), claims.member());
    assertEquals(MEMBER, claims.memberRequired());
    assertTrue(claims.hasRole("support"));
    assertFalse(claims.hasRole("moderator"));
    assertTrue(claims.hasScope("spots:read"));
    assertFalse(claims.hasScope("posts:write"));
    assertEquals(Optional.of("abc"), claims.clientId());
    assertEquals(List.of("https://api.example.test"), claims.audiences());
  }

  @Test
  void shouldHaveNoMemberWhenItIsMissingOrBlank()
  {
    AccessTokenClaims missing = new AccessTokenClaims(null, List.of(), List.of(), null, List.of());
    AccessTokenClaims blank = new AccessTokenClaims(" ", List.of(), List.of(), null, List.of());

    assertEquals(Optional.empty(), missing.member());
    assertEquals(Optional.empty(), blank.member());
    assertEquals(Optional.empty(), missing.clientId());
    assertThrows(InvalidAccessTokenException.class, missing::memberRequired);
  }
}
