package com.cruiseportal.staffaccess.portal;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.support.GenericConversionService;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.session.FlushMode;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
@org.springframework.scheduling.annotation.EnableScheduling
class StaffSecurityConfiguration {
    @Bean
    org.springframework.security.core.userdetails.UserDetailsService noDefaultAccounts() {
        return username -> {
            throw new org.springframework.security.core.userdetails.UsernameNotFoundException("Use Staff ID authentication");
        };
    }

    @Bean
    Argon2PasswordEncoder passwordEncoder() {
        return new Argon2PasswordEncoder(16, 32, 1, 65536, 3);
    }

    @Bean
    JdbcIndexedSessionRepository staffSessionRepository(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        var repository = new JdbcIndexedSessionRepository(jdbc, new TransactionTemplate(manager));
        repository.setFlushMode(FlushMode.ON_SAVE);
        repository.setDefaultMaxInactiveInterval(StaffSessions.INACTIVITY_LIMIT);
        repository.setCleanupCron("-");
        // The service checks expiry with the database clock while holding the session lock.
        // Suppress the repository's JVM-clock check on load. The service restores the interval before any save.
        repository.setGetSessionQuery("""
                SELECT s.primary_id, s.session_id, s.creation_time, s.last_access_time,
                       -1 AS max_inactive_interval, a.attribute_name, a.attribute_bytes
                FROM %TABLE_NAME% s LEFT JOIN %TABLE_NAME%_ATTRIBUTES a ON s.primary_id = a.session_primary_id
                WHERE s.session_id = ?
                """);
        repository.setIndexResolver(session -> {
            String id = ((org.springframework.session.Session) session).getAttribute("staffAccountId");
            return id == null ? java.util.Map.of() : java.util.Map.of(
                    org.springframework.session.FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, id);
        });
        var conversion = new GenericConversionService();
        conversion.addConverter(Object.class, byte[].class, value -> {
            if (!(value instanceof String) && !(value instanceof Long)) {
                throw new IllegalArgumentException("Unsupported session attribute");
            }
            // A closed JSON shape; text is Base64 encoded to avoid polymorphic object decoding.
            String json = value instanceof Long ? "{\"long\":" + value + "}"
                    : "{\"text\":\"" + Base64.getEncoder().encodeToString(
                    ((String) value).getBytes(StandardCharsets.UTF_8)) + "\"}";
            return json.getBytes(StandardCharsets.UTF_8);
        });
        conversion.addConverter(byte[].class, Object.class, bytes -> {
            String json = new String(bytes, StandardCharsets.UTF_8);
            if (json.matches("\\{\"long\":-?[0-9]+}")) {
                return Long.valueOf(json.substring(8, json.length() - 1));
            }
            if (json.matches("\\{\"text\":\"[A-Za-z0-9+/=]*\"}")) {
                return new String(Base64.getDecoder().decode(json.substring(9, json.length() - 2)), StandardCharsets.UTF_8);
            }
            throw new IllegalArgumentException("Invalid session attribute");
        });
        repository.setConversionService(conversion);
        return repository;
    }

    @Bean
    @org.springframework.core.annotation.Order(2)
    SecurityFilterChain staffChain(HttpSecurity http, StaffApiFilter filter, StaffCsrfTokenRepository repository) throws Exception {
        var handler = new CsrfTokenRequestAttributeHandler() {
            @Override
            public String resolveCsrfTokenValue(jakarta.servlet.http.HttpServletRequest request, CsrfToken token) {
                // The JSON API accepts raw tokens in its header only, never URL parameters.
                return request.getHeader(token.getHeaderName());
            }
        };
        return http.securityMatcher("/api/v1/staff/**")
                .csrf(csrf -> csrf.csrfTokenRepository(repository).csrfTokenRequestHandler(handler)
                        .requireCsrfProtectionMatcher(request -> request.getRequestURI().startsWith("/api/v1/staff/")
                                && CsrfFilter.DEFAULT_CSRF_MATCHER.matches(request)))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, auth) -> filter.authenticationRequired(request))
                        .accessDeniedHandler((request, response, denied) -> filter.accessDenied(request, denied)))
                .requestCache(cache -> cache.disable())
                .securityContext(context -> context.requireExplicitSave(true))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/api/v1/staff/auth/csrf", "/api/v1/staff/openapi").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/staff/auth/login", "/api/v1/staff/auth/logout").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/staff/auth/session")
                        .hasAnyAuthority(StaffApiFilter.AUTHORITY_STAFF, StaffApiFilter.AUTHORITY_TEMPORARY)
                        .requestMatchers(HttpMethod.POST, "/api/v1/staff/auth/password")
                        .hasAnyAuthority(StaffApiFilter.AUTHORITY_STAFF, StaffApiFilter.AUTHORITY_TEMPORARY)
                        .requestMatchers("/api/v1/staff/**").hasAuthority(StaffApiFilter.AUTHORITY_STAFF)
                        .anyRequest().denyAll())
                .addFilterBefore(filter, CsrfFilter.class)
                .addFilterAfter((request, response, chain) -> filter.dispatch(
                        (jakarta.servlet.http.HttpServletRequest) request,
                        (jakarta.servlet.http.HttpServletResponse) response, chain), AuthorizationFilter.class)
                .build();
    }

    @Bean
    org.springframework.boot.web.servlet.FilterRegistrationBean<StaffApiFilter> filterRegistration(StaffApiFilter filter) {
        var registration = new org.springframework.boot.web.servlet.FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
