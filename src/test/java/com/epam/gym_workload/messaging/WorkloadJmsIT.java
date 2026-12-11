
package com.epam.gym_workload.messaging;

import jakarta.jms.TextMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(properties = {"gym.messaging.enabled=true", "gym.workload.require-initial-snapshot=true",
        "gym.workload.http.enabled=false", "spring.sql.init.platform=mysql",
        "spring.jms.listener.concurrency=2", "spring.jms.listener.max-concurrency=2",
        "spring.datasource.hikari.connection-init-sql=SET SESSION innodb_lock_wait_timeout=1"})
class WorkloadJmsIT {

    @Container
    static final GenericContainer<?> BROKER = ClassicBroker.container();

    @Container
    static final GenericContainer<?> DATABASE = new GenericContainer<>("mysql:8.4")
            .withEnv("MYSQL_ROOT_PASSWORD", ClassicBroker.PASSWORD)
            .withEnv("MYSQL_DATABASE", "gym_workload")
            .withEnv("MYSQL_USER", "gym_workload")
            .withEnv("MYSQL_PASSWORD", ClassicBroker.PASSWORD)
            .withExposedPorts(3306)
            .waitingFor(Wait.forLogMessage(".*ready for connections.*port: 3306.*\\n", 1)
                    .withStartupTimeout(java.time.Duration.ofSeconds(120)));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.activemq.broker-url", () -> ClassicBroker.url(BROKER));
        registry.add("spring.activemq.user", () -> "workload");
        registry.add("spring.activemq.password", () -> ClassicBroker.PASSWORD);
        registry.add("spring.datasource.url", () -> "jdbc:mysql://%s:%d/gym_workload"
                .formatted(DATABASE.getHost(), DATABASE.getMappedPort(3306)));
        registry.add("spring.datasource.username", () -> "gym_workload");
        registry.add("spring.datasource.password", () -> ClassicBroker.PASSWORD);
    }

    private static final String QUERY = "{\"trainerUsername\":\"ana.rojas\",\"year\":2026,\"month\":10}";
    private static final String CHANGES = "workload.changes";
    private final JsonMapper json = JsonMapper.shared();

    @Autowired
    private JdbcTemplate database;

    @Test
    void rebuildsAndRecoversAnaClassesWithTwoConsumers(CapturedOutput output) throws Exception {
        JmsTemplate jms = ClassicBroker.operator(BROKER);
        assertThat(query(jms).path("status").intValue()).isEqualTo(503);

        String empty = """
                {"rebuildId":"%s","cutoff":0,"snapshot":{"trainers":[],"trainings":[]}}
                """.formatted(UUID.randomUUID());
        assertThat(request(jms, "workload.rebuild", empty).path("status").intValue()).isEqualTo(200);
        assertThat(query(jms).path("status").intValue()).isEqualTo(404);

        send(jms, change(UUID.randomUUID(), 1, 11, "60", "ADD"));
        send(jms, change(UUID.randomUUID(), 2, 12, "60", "ADD"));
        await(jms, report -> minutes(report) == 120);

        UUID repair = UUID.randomUUID();
        send(jms, change(repair, 3, 13, "null", "ADD"));
        send(jms, "{");
        var firstRejection = jms.receive("DLQ." + CHANGES);
        var secondRejection = jms.receive("DLQ." + CHANGES);
        assertThat(firstRejection).isNotNull();
        assertThat(secondRejection).isNotNull();
        assertThat(java.util.List.of(firstRejection.getStringProperty("failureReason"),
                secondRejection.getStringProperty("failureReason")))
                .containsExactlyInAnyOrder("INVALID_FIELDS", "INVALID_JSON");
        assertThat(minutes(query(jms))).isEqualTo(120);
        String repaired = change(repair, 3, 13, "45", "ADD");
        send(jms, repaired);
        await(jms, report -> minutes(report) == 165);
        send(jms, repaired);

        String snapshot = """
                {"rebuildId":"%s","cutoff":4,"snapshot":{"trainers":[{"trainerUsername":"ana.rojas",
                "profile":{"trainerFirstName":"Ana","trainerLastName":"Rojas","isActive":true,"revision":4}}],
                "trainings":[{"trainingId":11,"trainerUsername":"ana.rojas","trainingDate":"2026-10-20",
                "trainingDuration":60},{"trainingId":12,"trainerUsername":"ana.rojas","trainingDate":"2026-10-20",
                "trainingDuration":60},{"trainingId":13,"trainerUsername":"ana.rojas","trainingDate":"2026-10-20",
                "trainingDuration":45}]}}
                """.formatted(UUID.randomUUID());
        // Send without waiting to simulate an acknowledgement the caller never receives.
        jms.send("workload.rebuild", session -> {
            var message = session.createTextMessage(snapshot);
            message.setJMSReplyTo(session.createTemporaryQueue());
            message.setJMSCorrelationID(UUID.randomUUID().toString());
            return message;
        });
        assertThat(request(jms, "workload.rebuild", snapshot).path("body").path("cutoff").longValue()).isEqualTo(4);
        send(jms, change(UUID.randomUUID(), 4, 14, "60", "ADD"));
        send(jms, change(UUID.randomUUID(), 6, 15, "45", "DELETE"));
        send(jms, change(UUID.randomUUID(), 5, 15, "45", "ADD"));
        send(jms, profile(8, false));
        send(jms, profile(7, true));
        await(jms, report -> minutes(report) == 165
                && "INACTIVE".equals(report.path("body").path("status").stringValue()));
        assertThat(request(jms, "workload.rebuild", snapshot).path("status").intValue()).isEqualTo(200);
        assertThat(minutes(query(jms))).isEqualTo(165);

        // Hold the projection row until the first MySQL attempt times out.
        try (var connection = database.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.executeQuery("select id from workload_lock where id=1 for update").close();
                send(jms, change(UUID.randomUUID(), 9, 16, "45", "ADD"));
                long deadline = System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos();
                while (!output.getAll().contains("attempt=1 reason=PROCESSING_FAILURE")
                        && System.nanoTime() < deadline) {
                    Thread.sleep(25);
                }
                assertThat(output.getAll()).contains("attempt=1 reason=PROCESSING_FAILURE");
                connection.commit();
            }
        }
        await(jms, report -> minutes(report) == 210);
        assertThat(output.getAll()).contains(repair.toString(), "INVALID_FIELDS", "INVALID_JSON")
                .doesNotContain("ana.rojas", "Ana Rojas", ClassicBroker.PASSWORD, "\"trainingDuration\"");
    }

    private JsonNode query(JmsTemplate jms) throws Exception {
        return request(jms, "workload.queries", QUERY);
    }

    private JsonNode request(JmsTemplate jms, String queue, String body) throws Exception {
        String correlation = UUID.randomUUID().toString();
        TextMessage response = (TextMessage) jms.sendAndReceive(queue, session -> {
            var message = session.createTextMessage(body);
            message.setJMSCorrelationID(correlation);
            return message;
        });
        assertThat(response).isNotNull();
        assertThat(response.getJMSCorrelationID()).isEqualTo(correlation);
        return json.readTree(response.getText());
    }

    private void await(JmsTemplate jms, Predicate<JsonNode> expectation) throws Exception {
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(12).toNanos();
        JsonNode response;
        do {
            response = query(jms);
            if (expectation.test(response)) {
                return;
            }
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        assertThat(expectation.test(response)).isTrue();
    }

    private static long minutes(JsonNode response) {
        return response.path("body").path("periods").path(0).path("trainingDuration").asLong(-1L);
    }

    private static void send(JmsTemplate jms, String body) {
        jms.send(CHANGES, session -> session.createTextMessage(body));
    }

    private static String change(UUID id, long sequence, long trainingId, String duration, String action) {
        return """
                {"operationId":"%s","sequence":%d,"change":{"trainingId":%d,"trainerUsername":"ana.rojas",
                "trainerFirstName":"Ana","trainerLastName":"Rojas","isActive":true,"trainingDate":"2026-10-20",
                "trainingDuration":%s,"actionType":"%s"}}
                """.formatted(id, sequence, trainingId, duration, action);
    }

    private static String profile(long sequence, boolean active) {
        return """
                {"operationId":"%s","sequence":%d,"trainerUsername":"ana.rojas",
                "profile":{"trainerFirstName":"Ana","trainerLastName":"Rojas","isActive":%s,"revision":%d}}
                """.formatted(UUID.randomUUID(), sequence, active, sequence);
    }
}
