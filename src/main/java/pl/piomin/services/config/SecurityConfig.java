package pl.piomin.services.config;

import java.io.IOException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import tools.jackson.databind.json.JsonMapper;

@Configuration
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    private final JsonMapper mapper;

    public SecurityConfig(JsonMapper mapper) {
        this.mapper = mapper;
    }

    /** Only with the local profile: the H2 console has its own login form, so it skips the bearer-token chain. */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @ConditionalOnBooleanProperty("spring.h2.console.enabled")
    SecurityFilterChain h2ConsoleSecurityFilterChain(HttpSecurity http,
            @Value("${spring.h2.console.path:/h2-console}") String path) {
        return http
                .securityMatcher(path + "/**")
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                // The console posts forms with its own session token and renders inside frames
                .csrf(csrf -> csrf.disable())
                .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()))
                .build();
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) {
        var bearerEntryPoint = new BearerTokenAuthenticationEntryPoint();
        AuthenticationEntryPoint entryPoint = (request, response, ex) -> {
            bearerEntryPoint.commence(request, response, ex);
            writeProblem(request, response);
        };
        var bearerDeniedHandler = new BearerTokenAccessDeniedHandler();
        AccessDeniedHandler deniedHandler = (request, response, ex) -> {
            bearerDeniedHandler.handle(request, response, ex);
            writeProblem(request, response);
        };

        return http
                // Stateless API authenticated by bearer tokens only, so there is no cookie to forge
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(EndpointRequest.to("health")).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/**").hasAuthority("SCOPE_persons.read")
                        .requestMatchers("/api/**").hasAuthority("SCOPE_persons.write")
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> { })
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(deniedHandler))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(deniedHandler))
                .build();
    }

    private void writeProblem(HttpServletRequest request, HttpServletResponse response) throws IOException {
        HttpStatus status = HttpStatus.valueOf(response.getStatus());
        log.warn("Access rejected status={} method={} path={}", status.value(), request.getMethod(),
                request.getRequestURI());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), ProblemDetail.forStatus(status));
    }
}
