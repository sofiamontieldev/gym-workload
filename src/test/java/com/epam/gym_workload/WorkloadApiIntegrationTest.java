package com.epam.gym_workload;

import com.epam.gym_workload.workload.WorkloadContract.Snapshot;
import com.epam.gym_workload.workload.WorkloadService;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "gym.workload.require-initial-snapshot=true")
@AutoConfigureMockMvc
class WorkloadApiIntegrationTest {

    private static final String CHANGES = "/api/v1/trainer-workload-changes";
    private static final String REPORT = "/api/v1/reports/trainers/ana/workload";
    private static final KeyPair KEY_PAIR = keyPair();
    private static final NimbusJwtEncoder ENCODER = new NimbusJwtEncoder(new ImmutableJWKSet<>(
            new JWKSet(new RSAKey.Builder((RSAPublicKey) KEY_PAIR.getPublic())
                    .privateKey(KEY_PAIR.getPrivate()).build())));

    @DynamicPropertySource
    static void jwtKey(DynamicPropertyRegistry registry) throws Exception {
        var key = Files.createTempFile("workload-test-public", ".pem");
        key.toFile().deleteOnExit();
        Files.writeString(key, "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(KEY_PAIR.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n");
        registry.add("gym.workload.jwt.public-key-file", key::toString);
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:workload-api-test;DB_CLOSE_DELAY=-1");
    }

    @Autowired MockMvc mvc;
    @Autowired WorkloadService service;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void reset() {
        service.replaceProjection(new Snapshot(List.of(), List.of()));
    }

    @Test
    void blocksReportsUntilTheInitialSnapshotIsCommitted() throws Exception {
        jdbc.update("update workload_lock set snapshot_loaded = false where id = 1");
        send(UUID.randomUUID(), change(1, 45, "2026-11-12", "ADD")).andExpect(status().isOk());
        report("11").andExpect(status().isServiceUnavailable());
        service.replaceProjection(new Snapshot(List.of(), List.of()));
        report("11").andExpect(status().isNotFound());
    }

    @Test
    void addsAndCancelsByTrainingIdAndCalendarMonth() throws Exception {
        UUID add = UUID.randomUUID();
        send(add, change(1, 45, "2026-11-12", "ADD")).andExpect(status().isOk())
                .andExpect(header().string("X-Transaction-Id", "booking-test"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.trainingId").value(1))
                .andExpect(jsonPath("$.actionType").value("ADD"))
                .andExpect(jsonPath("$.result").value("APPLIED"))
                .andExpect(jsonPath("$.changeInMinutes").value(45))
                .andExpect(jsonPath("$.message").value("The trainer's workload changed by +45 min."));
        send(add, change(1, 45, "2026-11-12", "ADD")).andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("ALREADY_APPLIED"))
                .andExpect(jsonPath("$.changeInMinutes").value(0))
                .andExpect(jsonPath("$.message").value("This request was already processed."));
        send(UUID.randomUUID(), change(2, 30, "2026-11-20", "ADD")).andExpect(status().isOk());
        send(UUID.randomUUID(), change(3, 60, "2026-12-01", "ADD")).andExpect(status().isOk());
        report("11").andExpect(status().isOk()).andExpect(jsonPath("$.periods[0].trainingDuration").value(75))
                .andExpect(jsonPath("$.periods[0].trainingHours").value(1.25));
        UUID delete = UUID.randomUUID();
        send(delete, change(1, 45, "2026-11-12", "DELETE")).andExpect(status().isOk())
                .andExpect(jsonPath("$.trainingId").value(1))
                .andExpect(jsonPath("$.actionType").value("DELETE"))
                .andExpect(jsonPath("$.result").value("APPLIED"))
                .andExpect(jsonPath("$.changeInMinutes").value(-45))
                .andExpect(jsonPath("$.message").value("The trainer's workload changed by -45 min."));
        send(delete, change(1, 45, "2026-11-12", "DELETE")).andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("ALREADY_APPLIED"))
                .andExpect(jsonPath("$.changeInMinutes").value(0));
        report("11").andExpect(jsonPath("$.periods[0].trainingDuration").value(30));
        report("12").andExpect(jsonPath("$.periods[0].trainingDuration").value(60));
        report("1").andExpect(jsonPath("$.periods").isEmpty());
        send(UUID.randomUUID(), change(2, 30, "2026-11-20", "DELETE")).andExpect(status().isOk());
        report("11").andExpect(jsonPath("$.periods[0].trainingDuration").value(0));
    }

    @Test
    void rejectsConflictsAndDoesNotRestoreEarlyCancellation() throws Exception {
        UUID delete = UUID.randomUUID();
        send(delete, change(4, 15, "2026-11-01", "DELETE")).andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("NO_CHANGE"))
                .andExpect(jsonPath("$.changeInMinutes").value(0))
                .andExpect(jsonPath("$.message").value("The request was recorded with a 0-minute change."));
        send(UUID.randomUUID(), change(4, 15, "2026-11-01", "ADD")).andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("NO_CHANGE"))
                .andExpect(jsonPath("$.changeInMinutes").value(0));
        send(UUID.randomUUID(), change(4, 45, "2026-11-01", "ADD")).andExpect(status().isConflict());
        send(delete, change(4, 45, "2026-11-01", "DELETE")).andExpect(status().isConflict());
        report("11").andExpect(jsonPath("$.periods").isEmpty());
    }

    @Test
    void appliesConcurrentFirstEntriesWithoutLosingMinutes() throws Exception {
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> send(UUID.randomUUID(), change(11, 45, "2026-11-05", "ADD"))
                    .andExpect(status().isOk()));
            var second = executor.submit(() -> send(UUID.randomUUID(), change(12, 30, "2026-11-06", "ADD"))
                    .andExpect(status().isOk()));
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }
        report("11").andExpect(jsonPath("$.periods[0].trainingDuration").value(75));
    }

    @Test
    void validatesRequestsAndControlsErrors() throws Exception {
        report("11").andExpect(status().isNotFound());
        report("13").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("month"));
        mvc.perform(get(REPORT).param("month", "11").header("Authorization", token("workload.read")))
                .andExpect(status().isBadRequest());
        send(UUID.randomUUID(), change(1, 0, "2026-11-12", "ADD")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Training duration must be at least 1 minute."))
                .andExpect(jsonPath("$.errors[0].field").value("trainingDuration"));
        send(UUID.randomUUID(), change(1, 15, "2026-11-12", "OTHER")).andExpect(status().isBadRequest());
        mvc.perform(post(CHANGES).contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", token("workload.write")).content("{}")).andExpect(status().isBadRequest());
    }

    @Test
    void validatesServiceIdentityAudienceExpiryAndPermissions() throws Exception {
        mvc.perform(get(REPORT)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.type").value("/problems/service-authentication-required"))
                .andExpect(jsonPath("$.detail").value("Send a valid service token to access Workload."));
        mvc.perform(get(REPORT).header("Authorization", "Bearer invalid")).andExpect(status().isUnauthorized());
        mvc.perform(get(REPORT).header("Authorization",
                token("workload.read", "gym-crm-api", Instant.now().plusSeconds(120))))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(REPORT).header("Authorization",
                token("workload.read", "gym-workload", Instant.now().minusSeconds(120))))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(REPORT).header("Authorization", token("workload.write")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/access-denied"));
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/trainer-workload-changes']").exists());
    }

    @Test
    void keepsLatestProfileAndRebuildsFromCurrentSessions() throws Exception {
        var path = "/api/v1/trainers/ana/workload-profile";
        var latest = """
                {"trainerFirstName":"Ana","trainerLastName":"Mendoza","isActive":false,"revision":5}
                """;
        mvc.perform(put(path).header("Authorization", token("workload.write"))
                .contentType(MediaType.APPLICATION_JSON).content(latest)).andExpect(status().isCreated());
        mvc.perform(put(path).header("Authorization", token("workload.write"))
                .contentType(MediaType.APPLICATION_JSON).content(latest)).andExpect(status().isOk());
        mvc.perform(put(path).header("Authorization", token("workload.write"))
                .contentType(MediaType.APPLICATION_JSON).content(latest.replace("5", "3"))).andExpect(status().isOk());
        mvc.perform(put(path).header("Authorization", token("workload.write"))
                .contentType(MediaType.APPLICATION_JSON).content(latest.replace("Mendoza", "Quintero"))).andExpect(status().isConflict());
        mvc.perform(put(path).header("Authorization", token("workload.write"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(latest.replace("\"revision\":5", "\"revision\":6").replace("Mendoza", "Salazar")))
                .andExpect(status().isOk());
        send(UUID.randomUUID(), change(1, 45, "2026-11-12", "ADD")).andExpect(status().isOk());
        report("11").andExpect(jsonPath("$.lastName").value("Salazar"))
                .andExpect(jsonPath("$.status").value("INACTIVE"));
        var snapshot = """
                {"trainers":[{"trainerUsername":"ana","profile":{
                    "trainerFirstName":"Ana","trainerLastName":"Mendoza","isActive":false,"revision":5}}],
                 "trainings":[{"trainingId":8,"trainerUsername":"ana",
                    "trainingDate":"2026-11-20","trainingDuration":30}]}
                """;
        var rebuild = "/api/v1/trainer-workload-snapshots";
        mvc.perform(post(rebuild).header("Authorization", token("workload.write"))
                .contentType(MediaType.APPLICATION_JSON).content(snapshot)).andExpect(status().isForbidden());
        mvc.perform(post(rebuild).header("Authorization", token("workload.rebuild"))
                .contentType(MediaType.APPLICATION_JSON).content(snapshot)).andExpect(status().isOk());
        mvc.perform(post(rebuild).header("Authorization", token("workload.rebuild")).contentType(MediaType.APPLICATION_JSON)
                .content(snapshot.replace("\"trainingId\":8,\"trainerUsername\":\"ana\"",
                        "\"trainingId\":8,\"trainerUsername\":\"unknown\""))).andExpect(status().isBadRequest());
        report("11").andExpect(jsonPath("$.periods[0].trainingDuration").value(30));
    }

    private ResultActions send(UUID operation, String payload) throws Exception {
        return mvc.perform(post(CHANGES).header("Authorization", token("workload.write"))
                .header("Accept-Language", "es-CO")
                .header("X-Transaction-Id", "booking-test").header("Idempotency-Key", operation)
                .contentType(MediaType.APPLICATION_JSON).content(payload));
    }

    private ResultActions report(String month) throws Exception {
        return mvc.perform(get(REPORT).param("year", "2026").param("month", month)
                .header("Authorization", token("workload.read")));
    }

    private static String change(long id, int minutes, String date, String action) {
        return """
                {"trainingId":%d,"trainerUsername":"ana","trainerFirstName":"Ana",
                 "trainerLastName":"Vargas","isActive":true,"trainingDate":"%s",
                 "trainingDuration":%d,"actionType":"%s"}
                """.formatted(id, date, minutes, action);
    }

    private static String token(String scope) {
        return token(scope, "gym-workload", Instant.now().plusSeconds(120));
    }

    private static String token(String scope, String audience, Instant expiration) {
        var claims = JwtClaimsSet.builder().issuer("gym-crm").subject("gym-crm")
                .audience(List.of(audience)).expiresAt(expiration).claim("scope", scope).build();
        return "Bearer " + ENCODER.encode(JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).build(), claims)).getTokenValue();
    }

    private static KeyPair keyPair() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
