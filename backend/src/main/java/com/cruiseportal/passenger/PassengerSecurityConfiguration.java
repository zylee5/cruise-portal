package com.cruiseportal.passenger;

import com.cruiseportal.passenger.api.PassengerRouteHandler;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;

@Configuration
class PassengerSecurityConfiguration {
    @Bean
    @Order(1)
    SecurityFilterChain passengerChain(HttpSecurity http, PassengerAuthentication authentication, PassengerSessions sessions,
            ObjectMapper mapper, PlatformTransactionManager manager, List<PassengerRouteHandler> handlers, com.cruiseportal.LoginCapacity loginSlots) throws Exception {
        var api = new PassengerApi(authentication, sessions, mapper, manager, handlers, loginSlots);
        var headersOnly = new CsrfTokenRequestAttributeHandler() {
            @Override
            public String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken token) {
                return request.getHeader(token.getHeaderName());
            }
        };
        return http.securityMatcher(PassengerApi.PREFIX + "/**")
                .csrf(csrf -> csrf.csrfTokenRepository(api.csrf).csrfTokenRequestHandler(headersOnly))
                .exceptionHandling(errors -> errors.accessDeniedHandler((request, response, denied) -> api.csrfDenied(request)))
                .requestCache(cache -> cache.disable())
                .securityContext(context -> context.securityContextRepository(new NullSecurityContextRepository()))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .addFilterBefore(api, CsrfFilter.class)
                .addFilterAfter((request, response, chain) -> api.dispatch((HttpServletRequest) request), CsrfFilter.class)
                .build();
    }
}
