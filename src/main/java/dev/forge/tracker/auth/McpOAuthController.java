package dev.forge.tracker.auth;

import dev.forge.tracker.common.Problem;
import dev.forge.tracker.projects.ProjectService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;

@RestController
class McpOAuthController {
  static final String METADATA = "/.well-known/oauth-protected-resource/mcp";
  static final String AUTHORIZATION_METADATA = "/.well-known/oauth-authorization-server";
  static final String AUTHORIZE = "/oauth/authorize";
  static final String TOKEN = "/oauth/token";
  private static final ClassPathResource APPROVAL_PAGE =
      new ClassPathResource("static/oauth/approved.html");
  private static final ClassPathResource CONSENT_PAGE =
      new ClassPathResource("static/oauth/consent.html");
  private static final Pattern CHALLENGE = Pattern.compile("[A-Za-z0-9_-]{43}");
  private final String issuer;
  private final McpOAuth oauth;
  private final Identity identity;
  private final ProjectService projects;

  McpOAuthController(@Value("${tracker.public-origin}") String issuer, McpOAuth oauth,
      Identity identity, ProjectService projects) {
    this.issuer = issuer;
    this.oauth = oauth;
    this.identity = identity;
    this.projects = projects;
  }

  @GetMapping({METADATA, "/.well-known/oauth-protected-resource"})
  Map<String, Object> resourceMetadata() {
    return Map.of("resource", issuer + "/mcp", "authorization_servers", List.of(issuer),
        "scopes_supported", List.of(McpOAuth.SCOPE), "bearer_methods_supported", List.of("header"));
  }

  @GetMapping(AUTHORIZATION_METADATA)
  Map<String, Object> authorizationMetadata() {
    return Map.of("issuer", issuer, "authorization_endpoint", issuer + AUTHORIZE,
        "token_endpoint", issuer + TOKEN, "response_types_supported", List.of("code"),
        "grant_types_supported", List.of("authorization_code", "refresh_token"),
        "code_challenge_methods_supported", List.of("S256"),
        "token_endpoint_auth_methods_supported", List.of("none"),
        "scopes_supported", List.of(McpOAuth.SCOPE),
        "client_id_metadata_document_supported", true,
        "authorization_response_iss_parameter_supported", true);
  }

  @GetMapping(value = AUTHORIZE, produces = MediaType.TEXT_HTML_VALUE)
  ResponseEntity<String> consent(Authentication auth, @RequestParam MultiValueMap<String, String> input,
      HttpServletRequest request) throws IOException {
    Authorization authorization = authorization(input);
    Actor actor = account(auth);
    var available = projects.list(actor);
    var csrf = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
    String html = consentTemplate()
        .replace(placeholder("account"), HtmlUtils.htmlEscape(actor.username()))
        .replace(placeholder("fields"), authorizationFields(authorization, csrf))
        .replace(placeholder("projects"), projectOptions(available))
        .replace("data-oauth-approve=\"yes\"", available.isEmpty() ? "disabled" : "");
    return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).cacheControl(CacheControl.noStore()).body(html);
  }

  @GetMapping({"/oauth/approved", "/oauth/consent"})
  ResponseEntity<Void> templatePage() {
    return ResponseEntity.notFound().build();
  }

  @PostMapping(value = AUTHORIZE, consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
  ResponseEntity<?> authorize(Authentication auth, @RequestParam MultiValueMap<String, String> input,
      @RequestParam(value = "project", required = false) List<Long> selected) throws IOException {
    Authorization authorization = authorization(input);
    Actor actor = account(auth);
    var callback = UriComponentsBuilder.fromUriString(authorization.redirectUri())
        .queryParam("state", "{state}").queryParam("iss", "{issuer}");
    String decision = input.getFirst("decision");
    if ("deny".equals(decision)) {
      URI denied = callback.queryParam("error", "access_denied").encode()
          .buildAndExpand(authorization.state(), issuer).toUri();
      return redirect(denied);
    }
    if (!"allow".equals(decision) || selected == null || selected.isEmpty() || selected.size() > 100)
      throw Problem.bad("Select at least one project.");

    var available = projects.list(actor).stream().map(project -> ((Number) project.get("id")).longValue()).toList();
    if (!available.containsAll(selected)) throw Problem.forbidden();
    String code = oauth.authorize(actor, selected, authorization.challenge(),
        authorization.clientId(), authorization.redirectUri());
    URI approved = callback.queryParam("code", "{code}").encode()
        .buildAndExpand(authorization.state(), issuer, code).toUri();
    if (!APPROVAL_PAGE.exists()) return redirect(approved);

    return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).cacheControl(CacheControl.noStore())
        .header("Referrer-Policy", "no-referrer")
        .header("Refresh", "2; url=" + approved.toASCIIString())
        .body(APPROVAL_PAGE.getContentAsString(StandardCharsets.UTF_8));
  }

  private static ResponseEntity<Void> redirect(URI callback) {
    return ResponseEntity.status(303).cacheControl(CacheControl.noStore()).location(callback).build();
  }

  private static String consentTemplate() throws IOException {
    if (CONSENT_PAGE.exists()) return CONSENT_PAGE.getContentAsString(StandardCharsets.UTF_8);
    // The backend-only development task does not package frontend assets.
    return """
        <!doctype html>
        <html lang="en">
        <head><meta charset="utf-8"><title>Connect Codex to Forge</title></head>
        <body><main>
          <h1>Connect Codex to Forge</h1>
          <p>Signed in as <strong><template id="forge-oauth-account"></template></strong></p>
          <form method="post" action="/oauth/authorize">
            <template id="forge-oauth-fields"></template>
            <fieldset>
              <legend>Projects Codex can access</legend>
              <template id="forge-oauth-projects"></template>
            </fieldset>
            <p>Codex can work on tasks within your permissions for the selected projects.</p>
            <button name="decision" value="allow" data-oauth-approve="yes">Connect Codex</button>
            <button name="decision" value="deny">Cancel</button>
          </form>
        </main></body>
        </html>
        """;
  }

  private static String placeholder(String part) {
    return "<template id=\"forge-oauth-" + part + "\"></template>";
  }

  @PostMapping(value = TOKEN, consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
  ResponseEntity<Map<String, Object>> token(@RequestParam MultiValueMap<String, String> input) {
    try {
      String clientId = input.getFirst("client_id");
      if (!McpOAuth.knownClient(clientId)) throw new McpOAuth.OAuthError("invalid_client");
      if (input.containsKey("resource") && !List.of(issuer + "/mcp").equals(input.get("resource")))
        throw new McpOAuth.OAuthError("invalid_target");
      if (input.containsKey("scope") && !List.of(McpOAuth.SCOPE).equals(input.get("scope")))
        throw new McpOAuth.OAuthError("invalid_scope");
      String grant = input.getFirst("grant_type");
      if (grant == null) throw new McpOAuth.OAuthError("invalid_request");
      Map<String, Object> body = switch (grant) {
        case "authorization_code" -> oauth.exchange(
            input.getFirst("code"), input.getFirst("code_verifier"), clientId, input.getFirst("redirect_uri"));
        case "refresh_token" -> oauth.refresh(input.getFirst("refresh_token"), clientId);
        default -> throw new McpOAuth.OAuthError("unsupported_grant_type");
      };
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Pragma", "no-cache").body(body);
    } catch (McpOAuth.OAuthError error) {
      return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).header("Pragma", "no-cache")
          .body(Map.of("error", error.getMessage()));
    }
  }

  private Authorization authorization(MultiValueMap<String, String> input) {
    String challenge = input.getFirst("code_challenge");
    String state = input.getFirst("state");
    String clientId = input.getFirst("client_id");
    String redirectUri = input.getFirst("redirect_uri");
    if (!McpOAuth.validCallback(clientId, redirectUri)
        || !"code".equals(input.getFirst("response_type"))
        || !"S256".equals(input.getFirst("code_challenge_method"))
        || challenge == null || !CHALLENGE.matcher(challenge).matches()
        || state == null || state.isBlank() || state.length() > 512
        || (input.containsKey("scope") && !List.of(McpOAuth.SCOPE).equals(input.get("scope")))
        || (input.containsKey("resource") && !List.of(issuer + "/mcp").equals(input.get("resource"))))
      throw Problem.bad("Invalid OAuth authorization request.");
    return new Authorization(challenge, state, clientId, redirectUri);
  }

  private Actor account(Authentication auth) {
    Actor actor = identity.actor(auth);
    if (!actor.owner() && !"DEVELOPER".equals(actor.kind())) throw Problem.forbidden();
    return actor;
  }

  private static String projectOptions(List<Map<String, Object>> projects) {
    if (projects.isEmpty())
      return "<p class=\"muted\">You need access to a Forge project before you can connect Codex.</p>";
    var html = new StringBuilder();
    for (var project : projects) {
      html.append("<label><input type=\"checkbox\" name=\"project\" value=\"")
          .append(((Number) project.get("id")).longValue()).append("\"> ")
          .append(HtmlUtils.htmlEscape((String) project.get("name"))).append("</label>");
    }
    return html.toString();
  }

  private static String hidden(String name, String value) {
    return "<input type=\"hidden\" name=\"" + HtmlUtils.htmlEscape(name)
        + "\" value=\"" + HtmlUtils.htmlEscape(value) + "\">";
  }

  private static String authorizationFields(Authorization authorization, CsrfToken csrf) {
    return hidden(csrf.getParameterName(), csrf.getToken())
        + hidden("client_id", authorization.clientId())
        + hidden("redirect_uri", authorization.redirectUri()) + hidden("response_type", "code")
        + hidden("scope", McpOAuth.SCOPE) + hidden("code_challenge_method", "S256")
        + hidden("code_challenge", authorization.challenge()) + hidden("state", authorization.state());
  }

  private record Authorization(String challenge, String state, String clientId, String redirectUri) {}
}
