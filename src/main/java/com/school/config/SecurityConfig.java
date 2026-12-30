package com.school.config;

import com.school.model.Models.*;
import com.school.model.Repos;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.OncePerRequestFilter;
import javax.crypto.SecretKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

@Configuration
public class SecurityConfig {
    private final SecretKey key;
    private final long accessMinutes;
    private final Repos.Users users;

    public SecurityConfig(@Value("${app.jwt-secret}") String secret,
                          @Value("${app.access-minutes}") long accessMinutes, Repos.Users users) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)); // fails if under 32 bytes
        this.accessMinutes = accessMinutes;
        this.users = users;
    }

    public String accessToken(User u) {
        return Jwts.builder().subject(String.valueOf(u.id)).claim("ver", u.tokenVersion)
                .issuedAt(new Date()).expiration(Date.from(Instant.now().plusSeconds(accessMinutes * 60)))
                .signWith(key).compact();
    }

    @Bean
    public static PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }

    /** Reads the user from the database on every call, so suspend/delete works immediately. */
    private OncePerRequestFilter jwtFilter() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                    throws ServletException, IOException {
                String header = req.getHeader("Authorization");
                if (header != null && header.startsWith("Bearer ")) {
                    try {
                        Claims c = Jwts.parser().verifyWith(key).build().parseSignedClaims(header.substring(7)).getPayload();
                        User u = users.findById(Long.valueOf(c.getSubject())).orElse(null);
                        String uri = req.getRequestURI();
                        if (u != null && u.status == Status.SUSPENDED
                                && !uri.equals("/api/auth/logout") && !uri.equals("/api/auth/refresh")) {
                            // tell the browser right away, so a suspended admin is signed out on the very next click
                            res.setStatus(403);
                            res.setContentType("application/json");
                            res.getWriter().write("{\"code\":\"SUSPENDED\",\"message\":\""
                                    + ("SUBSCRIPTION".equals(u.suspendReason)
                                        ? "Your subscription time is over, so the account was suspended. Contact the superadmin to renew."
                                        : "Your account has been suspended by the superadmin.") + "\"}");
                            return;
                        }
                        if (u != null && u.status == Status.ACTIVE && c.get("ver", Integer.class) == u.tokenVersion) {
                            List<SimpleGrantedAuthority> roles = new ArrayList<>();
                            roles.add(new SimpleGrantedAuthority("ROLE_" + u.role));
                            if (u.owner) roles.add(new SimpleGrantedAuthority("ROLE_OWNER"));
                            SecurityContextHolder.getContext().setAuthentication(
                                    new UsernamePasswordAuthenticationToken(u, null, roles));
                        }
                    } catch (Exception ignored) {
                        // invalid or expired token: stays anonymous and gets 401 below
                    }
                }
                chain.doFilter(req, res);
            }
        };
    }

    @Bean
    SecurityFilterChain chain(HttpSecurity http, @Value("${app.cors-origin}") String origin) throws Exception {
        CorsConfiguration cors = new CorsConfiguration();
        List<String> origins = new ArrayList<>();
        for (String o : origin.split(",")) {
            o = o.trim().replaceAll("/+$", "");
            if (o.isEmpty()) continue;
            origins.add(o);
            // localhost and 127.0.0.1 are different origins to the browser: allow both
            if (o.contains("//localhost")) origins.add(o.replace("//localhost", "//127.0.0.1"));
            if (o.contains("//127.0.0.1")) origins.add(o.replace("//127.0.0.1", "//localhost"));
        }
        cors.setAllowedOrigins(origins);
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("*"));
        cors.setExposedHeaders(List.of("Content-Disposition"));
        cors.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cors);

        return http
            .csrf(c -> c.disable()) // no cookies are used for authentication
            .cors(c -> c.configurationSource(source))
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> a
                .requestMatchers("/api/auth/login", "/api/auth/login/verify", "/api/auth/refresh",
                        "/api/auth/logout", "/api/auth/forgot", "/api/auth/reset", "/api/jobs/*", "/error").permitAll()
                .requestMatchers("/api/super/superadmins/**", "/api/super/superadmins", "/api/super/audit").hasRole("OWNER")
                // deleting a school, or hiding it (deleting its admin login), is for the owner alone
                .requestMatchers(HttpMethod.DELETE, "/api/super/schools/*", "/api/super/schools/*/permanent").hasRole("OWNER")
                .requestMatchers("/api/super/**").hasRole("SUPERADMIN")
                // a superadmin may LOOK at school data; only the school admin and the owner may change it
                .requestMatchers(HttpMethod.GET, "/api/school/**").hasAnyRole("ADMIN", "SUPERADMIN")
                .requestMatchers("/api/school/**").hasAnyRole("ADMIN", "OWNER")
                .anyRequest().authenticated())
            .exceptionHandling(e -> e
                .authenticationEntryPoint((req, res, ex) -> write(res, 401, "Please log in again"))
                .accessDeniedHandler((req, res, ex) -> write(res, 403, "You do not have permission for this action")))
            .addFilterBefore(jwtFilter(), UsernamePasswordAuthenticationFilter.class)
            .build();
    }

    private static void write(HttpServletResponse res, int status, String message) throws IOException {
        res.setStatus(status);
        res.setContentType("application/json");
        res.getWriter().write("{\"message\":\"" + message + "\"}");
    }
}
