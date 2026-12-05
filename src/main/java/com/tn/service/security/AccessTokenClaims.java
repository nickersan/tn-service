package com.tn.service.security;

import java.util.List;
import java.util.Optional;

import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * What a verified access token says: who it is for, what they were when the session was made, and, for a token issued to a client
 * (an app acting for the member), which client and what it may do.
 */
@EqualsAndHashCode
@ToString
public final class AccessTokenClaims
{
  private final String member;
  private final List<String> roles;
  private final List<String> scopes;
  private final String clientId;
  private final List<String> audiences;

  public AccessTokenClaims(String member, List<String> roles, List<String> scopes, String clientId, List<String> audiences)
  {
    this.member = member == null || member.isBlank() ? null : member;
    this.roles = List.copyOf(roles);
    this.scopes = List.copyOf(scopes);
    this.clientId = clientId;
    this.audiences = List.copyOf(audiences);
  }

  /**
   * @return the member the token is for, from the configured claim; empty when it has none
   */
  public Optional<String> member()
  {
    return Optional.ofNullable(member);
  }

  public String memberRequired() throws InvalidAccessTokenException
  {
    return member().orElseThrow(() -> new InvalidAccessTokenException("no member"));
  }

  /**
   * @return the roles in the configured claim, in order
   */
  public List<String> roles()
  {
    return roles;
  }

  public boolean hasRole(String role)
  {
    return roles.contains(role);
  }

  /**
   * @return the scopes from {@code scope} (space-separated) or {@code scp} (a list)
   */
  public List<String> scopes()
  {
    return scopes;
  }

  public boolean hasScope(String scope)
  {
    return scopes.contains(scope);
  }

  /**
   * @return the client the token was issued to, from {@code client_id}, else {@code azp}, else {@code cid}; empty for a member's own sign-in
   */
  public Optional<String> clientId()
  {
    return Optional.ofNullable(clientId);
  }

  public List<String> audiences()
  {
    return audiences;
  }
}
