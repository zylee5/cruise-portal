package com.cruiseportal.passenger.portal;

import com.cruiseportal.LoginCapacity;
import com.cruiseportal.passenger.api.PassengerRouteHandler;
import com.cruiseportal.passenger.login.PassengerLogin;
import com.cruiseportal.passenger.profile.PassengerAccessService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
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
    SecurityFilterChain passengerChain(HttpSecurity http, PassengerLogin login, PassengerAccessService access,
            PassengerSessions sessions, ObjectMapper mapper, PlatformTransactionManager manager,
            List<PassengerRouteHandler> handlers, LoginCapacity loginSlots) throws Exception {
        var api = new PassengerApi(login, access, sessions, mapper, manager, handlers, loginSlots);
        var headersOnly = new CsrfTokenRequestAttributeHandler() {
            @Override
            public String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken token) {
                return request.getHeader(token.getHeaderName());
            }
        };
        return http.securityMatcher(PassengerApi.PREFIX + "/**")
                .csrf(csrf -> csrf.csrfTokenRepository(api.csrf).csrfTokenRequestHandler(headersOnly))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, auth) -> api.authenticationRequired(request))
                        .accessDeniedHandler((request, response, denied) -> api.accessDenied(request, denied)))
                .requestCache(cache -> cache.disable())
                .securityContext(context -> context.securityContextRepository(new NullSecurityContextRepository()))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, PassengerApi.PREFIX + "/auth/csrf", PassengerApi.PREFIX + "/openapi").permitAll()
                        .requestMatchers(HttpMethod.POST, PassengerApi.PREFIX + "/auth/login", PassengerApi.PREFIX + "/auth/logout").permitAll()
                        .requestMatchers(PassengerApi.PREFIX + "/**").hasAuthority(PassengerApi.AUTHORITY)
                        .anyRequest().denyAll())
                .addFilterBefore(api, CsrfFilter.class)
                .addFilterAfter((request, response, chain) -> api.dispatch(
                        (HttpServletRequest) request, (HttpServletResponse) response, chain), AuthorizationFilter.class)
                .build();
    }
}
