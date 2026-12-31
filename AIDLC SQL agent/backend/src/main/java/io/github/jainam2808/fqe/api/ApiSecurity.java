/* Learning walkthrough
 * Configures Spring Security for bearer-token requests.
 * Its filter establishes identity before protected controllers run, while explicit public endpoints permit the workbench to load.
 */
package io.github.jainam2808.fqe.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

@Configuration
public class ApiSecurity {
    @Bean
    SecurityFilterChain security(HttpSecurity http,
            @Value("${fqe.api.primary-token}") String primary,
            @Value("${fqe.api.reviewer-token}") String reviewer) throws Exception {
        var tokens = new ApiTokens(primary, reviewer);
        return http.csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable).httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable).requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> unauthorized(response))
                        .accessDeniedHandler((request, response, exception) ->
                                error(response, 403, "FORBIDDEN", "Operator access required")))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/assets/**", "/v1/healthz").permitAll()
                        .requestMatchers(HttpMethod.HEAD, "/", "/index.html", "/assets/**", "/v1/healthz").permitAll()
                        .requestMatchers("/v1/workers/health").hasRole("OPERATOR")
                        .anyRequest().authenticated())
                .addFilterBefore(new BearerFilter(tokens), AnonymousAuthenticationFilter.class)
                .build();
    }

    private static final class BearerFilter extends OncePerRequestFilter {
        private final ApiTokens tokens;
        private BearerFilter(ApiTokens tokens) { this.tokens = tokens; }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            String path = request.getServletPath();
            boolean read = "GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod());
            if (read && ("/".equals(path) || "/index.html".equals(path) || "/v1/healthz".equals(path) || path.startsWith("/assets/"))) {
                chain.doFilter(request, response);
                return;
            }
            String header = request.getHeader("Authorization");
            String owner = header != null && header.startsWith("Bearer ") ? tokens.identify(header.substring(7)) : null;
            if (owner == null) { unauthorized(response); return; }

            // Reject oversized or unbounded JSON before the controller deserializes it.
            if ("POST".equals(request.getMethod()) && ("/v1/queries".equals(request.getServletPath())
                    || "/v1/agent/plan".equals(request.getServletPath()))) {
                long length = request.getContentLengthLong();
                if (length < 0) { error(response, 411, "LENGTH_REQUIRED", "Content-Length is required"); return; }
                if (length > 65536) { error(response, 413, "PAYLOAD_TOO_LARGE", "Request body exceeds 64 KiB"); return; }
            }
            var context = SecurityContextHolder.createEmptyContext();
            var role = "jainam".equals(owner) ? "ROLE_OPERATOR" : "ROLE_USER";
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(owner, null,
                    List.of(new SimpleGrantedAuthority(role))));
            SecurityContextHolder.setContext(context);
            try { chain.doFilter(request, response); }
            finally { SecurityContextHolder.clearContext(); }
        }
    }

    private static void unauthorized(HttpServletResponse response) throws IOException {
        response.setHeader("WWW-Authenticate", "Bearer");
        error(response, 401, "UNAUTHORIZED", "Valid API bearer token required");
    }

    private static void error(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
    }
}
