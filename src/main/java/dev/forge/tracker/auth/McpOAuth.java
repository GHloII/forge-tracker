package dev.forge.tracker.auth;

import dev.forge.tracker.common.Problem;
import dev.forge.tracker.persistence.Database;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class McpOAuth {
  private static final String LEGACY_CLIENT = "forge-codex";
  private static final String LEGACY_CALLBACK = "http://127.0.0.1:3219/callback";
  // Pin the redirect hosts and path published in Codex's shared native client metadata.
  private static final String CODEX_CLIENT = "https://chatgpt.com/oauth/codex/client.json";
  private static final Pattern CODEX_CALLBACK =
      Pattern.compile("http://(?:127\\.0\\.0\\.1|localhost):([1-9][0-9]{0,4})/callback");
  static final String SCOPE = "mcp";
  private static final int ACCESS_SECONDS = 3600;
  private static final Pattern VERIFIER = Pattern.compile("[A-Za-z0-9._~-]{43,128}");
  private final SecureRandom random = new SecureRandom();
  private final Database db;
  private final AgentTokens tokens;

  McpOAuth(Database db, AgentTokens tokens) {
    this.db = db;
    this.tokens = tokens;
  }

  static boolean knownClient(String clientId) {
    return LEGACY_CLIENT.equals(clientId) || CODEX_CLIENT.equals(clientId);
  }

  static boolean validCallback(String clientId, String redirectUri) {
    if (LEGACY_CLIENT.equals(clientId)) return LEGACY_CALLBACK.equals(redirectUri);
    if (!CODEX_CLIENT.equals(clientId) || redirectUri == null) return false;
    var callback = CODEX_CALLBACK.matcher(redirectUri);
    return callback.matches() && Integer.parseInt(callback.group(1)) <= 65535;
  }

  @Transactional
  public String authorize(
      Actor actor, List<Long> projects, String challenge, String clientId, String redirectUri) {
    if (actor.agent() || projects.isEmpty() || projects.size() > 100) throw Problem.bad("Select at least one project.");
    String code = secret();
    Instant now = Instant.now();
    db.execute("DELETE FROM mcp_oauth_codes WHERE julianday(expires_at)<=julianday(?)", now.toString());
    db.execute(
        "INSERT INTO mcp_oauth_codes(hash,challenge,account_id,projects,expires_at,client_id,redirect_uri)"
            + " VALUES(?,?,?,?,?,?,?)",
        AgentTokens.hash(code), challenge, actor.id(),
        projects.stream().distinct().map(Objects::toString).collect(Collectors.joining(",")),
        now.plusSeconds(120).toString(), clientId, redirectUri);
    return code;
  }

  @Transactional
  public Map<String, Object> exchange(
      String code, String verifier, String clientId, String redirectUri) {
    requireGrant(code != null && code.length() == 43 && verifier != null
        && VERIFIER.matcher(verifier).matches() && validCallback(clientId, redirectUri));
    String hash = AgentTokens.hash(code);
    Code grant = db.optional(
            Code.class,
            "SELECT challenge,account_id,projects FROM mcp_oauth_codes WHERE hash=?"
                + " AND client_id=? AND redirect_uri=? AND julianday(expires_at)>julianday(?)",
            hash, clientId, redirectUri, Instant.now().toString())
        .orElseThrow(McpOAuth::invalidGrant);
    String challenge = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(HexFormat.of().parseHex(AgentTokens.hash(verifier)));
    requireGrant(MessageDigest.isEqual(
        grant.challenge().getBytes(StandardCharsets.US_ASCII),
        challenge.getBytes(StandardCharsets.US_ASCII)));
    db.execute("DELETE FROM mcp_oauth_codes WHERE hash=?", hash);
    Actor actor = db.optional(
            Actor.class,
            "SELECT id,username,kind,NULL AS token_id,NULL AS project_id,NULL AS token_permission"
                + " FROM users WHERE id=? AND enabled=1 AND kind IN ('OWNER','DEVELOPER')",
            grant.accountId())
        .orElseThrow(McpOAuth::invalidGrant);
    List<Long> projects = Arrays.stream(grant.projects().split(",")).map(Long::valueOf).toList();
    Instant now = Instant.now();
    Map<String, Object> token;
    try {
      token = tokens.connectOAuth(actor, projects, now.plusSeconds(ACCESS_SECONDS).toString());
    } catch (Problem rejected) {
      throw invalidGrant();
    }
    db.execute("DELETE FROM mcp_oauth_refresh_tokens WHERE julianday(expires_at)<=julianday(?)", now.toString());
    return tokenResponse(
        ((Number) token.get("id")).longValue(),
        (String) token.get("token"),
        now.plus(90, ChronoUnit.DAYS).toString(),
        ACCESS_SECONDS,
        clientId);
  }

  @Transactional(noRollbackFor = OAuthError.class)
  public Map<String, Object> refresh(String raw, String clientId) {
    requireGrant(raw != null && raw.length() == 43);
    Instant now = Instant.now();
    String hash = AgentTokens.hash(raw);
    Refresh grant = db.optional(
            Refresh.class,
            """
            SELECT r.token_id,r.expires_at,r.used
            FROM mcp_oauth_refresh_tokens r JOIN tokens t ON t.id=r.token_id
            JOIN users a ON a.id=t.user_id JOIN users h ON h.id=a.account_id
            WHERE r.hash=? AND r.client_id=? AND julianday(r.expires_at)>julianday(?) AND t.revoked=0
              AND a.enabled=1 AND a.kind='AGENT' AND h.enabled=1 AND h.kind IN ('OWNER','DEVELOPER')
            """,
            hash, clientId, now.toString())
        .orElseThrow(McpOAuth::invalidGrant);
    if (grant.used() != 0) {
      db.execute("UPDATE tokens SET revoked=1 WHERE id=?", grant.tokenId());
      throw invalidGrant();
    }
    long lifetime = Math.min(ACCESS_SECONDS, ChronoUnit.SECONDS.between(now, Instant.parse(grant.expiresAt())));
    requireGrant(lifetime > 0);
    String access = "ft_" + secret();
    db.execute("UPDATE mcp_oauth_refresh_tokens SET used=1 WHERE hash=?", hash);
    db.execute("UPDATE tokens SET hash=?,expires_at=? WHERE id=?",
        AgentTokens.hash(access), now.plusSeconds(lifetime).toString(), grant.tokenId());
    return tokenResponse(grant.tokenId(), access, grant.expiresAt(), lifetime, clientId);
  }

  private Map<String, Object> tokenResponse(
      long id, String access, String refreshExpires, long lifetime, String clientId) {
    String refresh = secret();
    db.execute("INSERT INTO mcp_oauth_refresh_tokens(hash,token_id,expires_at,client_id) VALUES(?,?,?,?)",
        AgentTokens.hash(refresh), id, refreshExpires, clientId);
    return Map.of("access_token", access, "token_type", "Bearer", "expires_in", lifetime,
        "refresh_token", refresh, "scope", SCOPE);
  }

  private String secret() {
    byte[] bytes = new byte[32];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private static void requireGrant(boolean valid) {
    if (!valid) throw invalidGrant();
  }

  private static OAuthError invalidGrant() {
    return new OAuthError("invalid_grant");
  }

  record Code(String challenge, long accountId, String projects) {}
  record Refresh(long tokenId, String expiresAt, int used) {}

  static class OAuthError extends RuntimeException {
    OAuthError(String error) {
      super(error);
    }
  }
}
