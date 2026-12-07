package com.epam.gym_workload.api;

import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

@Configuration
@SecurityScheme(name = "serviceJwt", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
class WorkloadSecurity {

    @Bean
    SecurityFilterChain workloadSecurityFilter(HttpSecurity http, ObjectMapper json) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers("/actuator/health/**", "/v3/api-docs/**", "/swagger-ui.html",
                                "/swagger-ui/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/trainer-workload-changes")
                        .hasAuthority("SCOPE_workload.write")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/trainers/*/workload-profile")
                        .hasAuthority("SCOPE_workload.write")
                        .requestMatchers(HttpMethod.GET, "/api/v1/reports/trainers/*/workload")
                        .hasAuthority("SCOPE_workload.read")
                        .requestMatchers(HttpMethod.POST, "/api/v1/trainer-workload-snapshots")
                        .hasAuthority("SCOPE_workload.rebuild")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> { })
                        .authenticationEntryPoint((request, response, exception) -> {
                            response.setHeader("WWW-Authenticate", "Bearer");
                            response.setStatus(HttpStatus.UNAUTHORIZED.value());
                            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                            var problem = WorkloadErrors.problem(HttpStatus.UNAUTHORIZED,
                                    "Send a valid service token to access Workload.");
                            problem.setType(URI.create("/problems/service-authentication-required"));
                            json.writeValue(response.getOutputStream(), problem);
                        })
                        .accessDeniedHandler((request, response, exception) -> {
                            response.setStatus(HttpStatus.FORBIDDEN.value());
                            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                            var problem = WorkloadErrors.problem(HttpStatus.FORBIDDEN,
                                    "Use a service token with permission for this request.");
                            problem.setType(URI.create("/problems/access-denied"));
                            json.writeValue(response.getOutputStream(), problem);
                        }))
                .build();
    }

    @Bean
    JwtDecoder workloadJwtDecoder(@Value("${gym.workload.jwt.public-key-file:}") String keyFile) throws IOException {
        if (keyFile.isBlank()) {
            // The standalone skeleton exposes health. Every protected operation still requires a real service key.
            return token -> { throw new BadJwtException("No service verification key configured"); };
        }
        try (var input = Files.newInputStream(Path.of(keyFile))) {
            var decoder = NimbusJwtDecoder.withPublicKey(RsaKeyConverters.x509().convert(input)).build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                    JwtValidators.createDefaultWithIssuer("gym-crm"),
                    new JwtAudienceValidator("gym-workload"),
                    new JwtClaimValidator<>("sub", "gym-crm"::equals),
                    new JwtClaimValidator<>("exp", java.util.Objects::nonNull)));
            return decoder;
        }
    }
}
