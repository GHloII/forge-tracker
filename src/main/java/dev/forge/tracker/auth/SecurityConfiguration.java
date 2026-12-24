package dev.forge.tracker.auth;

import dev.forge.tracker.common.Problem;
import dev.forge.tracker.persistence.Database;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.server.AbstractServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
public class SecurityConfiguration {
  private static final String COOKIE_RENEWED_AT = SecurityConfiguration.class.getName() + ".cookieRenewedAt";

  @Bean
  WebServerFactoryCustomizer<AbstractServletWebServerFactory> browserSessionStore(
      @Value("${tracker.data-dir}") String dataDirectory) {
    return factory -> {
      var session = factory.getSession();
      if (!session.isPersistent() || session.getStoreDir() != null) return;

      Path directory = Path.of(dataDirectory).resolve("browser-sessions").toAbsolutePath();
      try {
        if (directory.getFileSystem().supportedFileAttributeViews().contains("posix")) {
          var permissions = PosixFilePermissions.fromString("rwx------");
          Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(permissions));
          Files.setPosixFilePermissions(directory, permissions);
        } else {
          Files.createDirectories(directory);
        }
      } catch (IOException ex) {
        throw new UncheckedIOException("Could not prepare the browser session directory", ex);
      }
      session.setStoreDir(directory.toFile());
    };
  }

  @Bean
  PasswordEncoder passwords() {
    return new BCryptPasswordEncoder(12);
  }

  @Bean
  UserDetailsService users(Database db) {
    return name ->
        db
            .rows("SELECT * FROM users WHERE username=? AND enabled=1 AND kind<>'AGENT'", name)
            .stream()
            .findFirst()
            .map(
                u ->
                    User.withUsername((String) u.get("username"))
                        .password((String) u.get("password_hash"))
                        .roles((String) u.get("kind"))
                        .build())
            .orElseThrow(() -> new UsernameNotFoundException("Invalid credentials"));
  }

  @Bean
  @Order(1)
  SecurityFilterChain mcp(
      HttpSecurity http, AgentTokens tokens, @Value("${tracker.public-origin}") String origin)
      throws Exception {
    return http.securityMatcher("/mcp", "/mcp/**")
        .csrf(c -> c.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(a -> a.anyRequest().authenticated())
        .exceptionHandling(
            e ->
                e.authenticationEntryPoint(
                    (req, res, ex) ->
                        mcpUnauthorized(res, origin, false)))
        .addFilterBefore(
            new OncePerRequestFilter() {
              @Override
              protected boolean shouldNotFilterAsyncDispatch() {
                return false;
              }

              @Override
              protected void doFilterInternal(
                  HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                  throws ServletException, IOException {
                String suppliedOrigin = req.getHeader("Origin");
                if (suppliedOrigin != null && !origin.equals(suppliedOrigin)) {
                  json(res, 403, "ORIGIN", "Origin is not allowed.");
                  return;
                }
                String header = req.getHeader("Authorization");
                try {
                  if (header != null && header.startsWith("Bearer ")) {
                    Actor actor = tokens.authenticate(header.substring(7));
                    SecurityContextHolder.getContext()
                        .setAuthentication(
                            new UsernamePasswordAuthenticationToken(actor, null, List.of()));
                  }
                  chain.doFilter(req, res);
                } catch (Problem ex) {
                  mcpUnauthorized(res, origin, true);
                } finally {
                  SecurityContextHolder.clearContext();
                }
              }
            },
            UsernamePasswordAuthenticationFilter.class)
        .build();
  }

  @Bean
  @Order(2)
  SecurityFilterChain mcpOAuthEndpoints(HttpSecurity http) throws Exception {
    return http.securityMatcher(
            McpOAuthController.AUTHORIZE, McpOAuthController.TOKEN, McpOAuthController.METADATA,
            "/.well-known/oauth-protected-resource", McpOAuthController.AUTHORIZATION_METADATA,
            "/login", "/default-ui.css")
        .csrf(csrf -> csrf.ignoringRequestMatchers(McpOAuthController.TOKEN))
        .authorizeHttpRequests(auth -> auth.requestMatchers(McpOAuthController.AUTHORIZE)
            .hasAnyRole("OWNER", "DEVELOPER").anyRequest().permitAll())
        .formLogin(Customizer.withDefaults())
        .addFilterAfter(renewBrowserSessionCookie(), AuthorizationFilter.class)
        .headers(headers -> headers.contentSecurityPolicy(csp -> csp.policyDirectives(
            "default-src 'none'; style-src 'self' 'unsafe-inline'; form-action 'self';"
                + " frame-ancestors 'none'; base-uri 'none'")))
        .build();
  }

  @Bean
  @Order(3)
  SecurityFilterChain browser(HttpSecurity http) throws Exception {
    String contentSecurityPolicy = browserContentSecurityPolicy();
    return http.authorizeHttpRequests(
            a ->
                a.requestMatchers(dev.forge.tracker.common.PageController.PAGE_PATH)
                    .permitAll()
                    .requestMatchers(
                        "/api/csrf",
                        "/api/login",
                        "/api/register",
                        "/actuator/health",
                        "/",
                        "/index.html",
                        "/_app/**",
                        "/favicon.svg")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .formLogin(
            f ->
                f.loginProcessingUrl("/api/login")
                    .successHandler((q, r, a) -> {
                      extendBrowserSession(q);
                      json(r, 200, "OK", "Signed in.");
                    })
                    .failureHandler(
                        (q, r, e) ->
                            json(r, 401, "INVALID_CREDENTIALS", "Invalid username or password.")))
        .addFilterAfter(renewBrowserSessionCookie(), AuthorizationFilter.class)
        .logout(
            l ->
                l.logoutUrl("/api/logout")
                    .deleteCookies("JSESSIONID")
                    .logoutSuccessHandler((q, r, a) -> json(r, 200, "OK", "Signed out.")))
        .exceptionHandling(
            e ->
                e.authenticationEntryPoint(
                        (q, r, ex) -> json(r, 401, "UNAUTHENTICATED", "Please sign in."))
                    .accessDeniedHandler(
                        (q, r, ex) ->
                            json(
                                r,
                                403,
                                ex instanceof org.springframework.security.web.csrf.CsrfException
                                    ? "CSRF_EXPIRED"
                                    : "FORBIDDEN",
                                ex instanceof org.springframework.security.web.csrf.CsrfException
                                    ? "Your session token expired. Please retry."
                                    : "You do not have permission for this action.")))
        .headers(
            h ->
                h.contentSecurityPolicy(
                    c ->
                        c.policyDirectives(contentSecurityPolicy)))
        .build();
  }

  private static HttpSession extendBrowserSession(HttpServletRequest request) {
    HttpSession session = request.getSession(false);
    int lifetime = request.getServletContext().getSessionCookieConfig().getMaxAge();
    if (session != null && lifetime > 0 && session.getMaxInactiveInterval() != lifetime)
      session.setMaxInactiveInterval(lifetime);
    return session;
  }

  private static OncePerRequestFilter renewBrowserSessionCookie() {
    return new OncePerRequestFilter() {
      @Override
      protected void doFilterInternal(
          HttpServletRequest request, HttpServletResponse response, FilterChain chain)
          throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()
            && !(authentication instanceof AnonymousAuthenticationToken)) {
          HttpSession session = extendBrowserSession(request);
          var config = request.getServletContext().getSessionCookieConfig();
          int lifetime = config.getMaxAge();
          if (session != null && lifetime > 0) {
            long now = System.currentTimeMillis();
            long interval = Math.min(Duration.ofDays(1).toMillis(), lifetime * 500L);
            if (!(session.getAttribute(COOKIE_RENEWED_AT) instanceof Long renewed)
                || now - renewed >= interval) {
              Cookie cookie = new Cookie(config.getName() == null ? "JSESSIONID" : config.getName(), session.getId());
              String path = request.getContextPath();
              cookie.setPath(config.getPath() != null ? config.getPath() : path.isEmpty() ? "/" : path);
              if (config.getDomain() != null) cookie.setDomain(config.getDomain());
              cookie.setHttpOnly(config.isHttpOnly());
              cookie.setSecure(config.isSecure() || request.isSecure());
              cookie.setMaxAge(lifetime);
              response.addCookie(cookie);
              session.setAttribute(COOKIE_RENEWED_AT, now);
            }
          }
        }
        chain.doFilter(request, response);
      }
    };
  }

  private static String browserContentSecurityPolicy() throws Exception {
    // Each prerendered page and the client fallback have their own generated bootstrap.
    // API-only development can run beside Vite without a packaged frontend.
    var hashes = new LinkedHashSet<String>();
    var scriptPattern = Pattern.compile("<script\\b[^>]*>(.*?)</script>", Pattern.DOTALL);
    for (var page : new PathMatchingResourcePatternResolver().getResources("classpath*:static/**/*.html")) {
      var scripts = scriptPattern.matcher(page.getContentAsString(StandardCharsets.UTF_8));
      while (scripts.find()) {
        String script = scripts.group(1);
        if (!script.isBlank()) {
          byte[] digest = MessageDigest.getInstance("SHA-256").digest(script.getBytes(StandardCharsets.UTF_8));
          hashes.add(" 'sha256-" + Base64.getEncoder().encodeToString(digest) + "'");
        }
      }
    }
    return "default-src 'self'; script-src 'self'" + String.join("", hashes)
        + "; style-src 'self' 'unsafe-inline'; img-src 'self' blob:; connect-src 'self';"
        + " frame-ancestors 'none'; base-uri 'self'; form-action 'self'";
  }

  private static void json(HttpServletResponse response, int status, String code, String message)
      throws IOException {
    response.setStatus(status);
    response.setContentType("application/json");
    response.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
  }

  private static void mcpUnauthorized(HttpServletResponse response, String origin, boolean invalid)
      throws IOException {
    response.setHeader("WWW-Authenticate",
        "Bearer resource_metadata=\"" + origin + McpOAuthController.METADATA + "\", scope=\""
            + McpOAuth.SCOPE + "\"" + (invalid ? ", error=\"invalid_token\"" : ""));
    if (invalid) json(response, 401, "INVALID_TOKEN", "Agent token is invalid, expired or revoked.");
    else json(response, 401, "UNAUTHENTICATED", "A valid agent bearer token is required.");
  }
}
