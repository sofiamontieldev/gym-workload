
package com.epam.gym_workload.messaging;

import com.epam.gym_workload.workload.WorkloadConflictException;
import com.epam.gym_workload.workload.WorkloadNotFoundException;
import com.epam.gym_workload.workload.WorkloadNotReadyException;
import com.epam.gym_workload.workload.WorkloadService;
import jakarta.jms.MessageProducer;
import jakarta.jms.Queue;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import jakarta.validation.Validation;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.TransientDataAccessResourceException;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkloadListenerTest {

    private static final String TRAINER_USERNAME = "ana.rojas";
    private static final jakarta.validation.ValidatorFactory VALIDATION = Validation.buildDefaultValidatorFactory();

    private final UUID operationId = UUID.randomUUID();
    private final WorkloadService service = mock(WorkloadService.class);
    private final JsonMapper json = JsonMapper.shared();
    private final WorkloadListener listener = new WorkloadListener(service, VALIDATION.getValidator(), json);
    private final TextMessage request = mock(TextMessage.class);
    private final TextMessage sent = mock(TextMessage.class);
    private final Queue queue = mock(Queue.class);
    private final Queue replyQueue = mock(Queue.class);
    private final MessageProducer producer = mock(MessageProducer.class);
    private final Session session = mock(Session.class);

    @BeforeEach
    void setUp() throws Exception {
        when(request.getJMSDestination()).thenReturn(queue);
        when(queue.getQueueName()).thenReturn("workload.changes");
        when(request.getJMSReplyTo()).thenReturn(replyQueue);
        when(request.getJMSCorrelationID()).thenReturn("opaque-correlation");
        when(session.createQueue("DLQ.workload.changes")).thenReturn(replyQueue);
        when(session.createProducer(replyQueue)).thenReturn(producer);
        when(session.createTextMessage(any())).thenReturn(sent);
    }

    @AfterAll
    static void closeValidator() {
        VALIDATION.close();
    }

    @Test
    void consumesAnaClass() throws Exception {
        when(request.getText()).thenReturn(change("45"));
        listener.change(request, session);
        verify(service).apply(eq(operationId), any(), eq(1L));
        verifyNoInteractions(producer);
    }

    @Test
    void consumesAnaProfile() throws Exception {
        when(request.getText()).thenReturn("""
                {"operationId":"%s","sequence":2,"trainerUsername":"ana.rojas",
                "profile":{"trainerFirstName":"Ana","trainerLastName":"Rojas","isActive":false,"revision":2}}
                """.formatted(operationId));
        listener.change(request, session);
        verify(service).updateProfile(eq(TRAINER_USERNAME), any(), eq(2L), eq(operationId));
    }

    @Test
    void quarantinesAnaClassWithoutDuration() throws Exception {
        when(request.getText()).thenReturn(change("null"));
        listener.change(request, session);
        verify(sent).setStringProperty("failureReason", "INVALID_FIELDS");
        verify(sent).setStringProperty("operationId", operationId.toString());
        verify(producer).send(sent);
        verifyNoInteractions(service);
    }

    @Test
    void quarantinesMalformedJson() throws Exception {
        when(request.getText()).thenReturn("{");
        listener.change(request, session);
        verify(sent).setStringProperty("failureReason", "INVALID_JSON");
        verify(producer).send(sent);
        verifyNoInteractions(service);
    }

    @Test
    void rollsBackOnTemporaryFailure() throws Exception {
        when(request.getText()).thenReturn(change("45"));
        when(service.apply(eq(operationId), any(), eq(1L)))
                .thenThrow(new TransientDataAccessResourceException("sensitive detail"));
        assertThatThrownBy(() -> listener.change(request, session)).hasMessage("PROCESSING_FAILURE");
        verifyNoInteractions(producer);
    }

    @Test
    void returnsCorrelatedNotReadyResponse() throws Exception {
        when(request.getText()).thenReturn("{\"trainerUsername\":\"ana.rojas\"}");
        when(service.find(TRAINER_USERNAME, null, null)).thenThrow(new WorkloadNotReadyException());
        listener.query(request, session);
        assertReply(503);
    }

    @Test
    void returnsCorrelatedNotFoundResponse() throws Exception {
        when(request.getText()).thenReturn("{\"trainerUsername\":\"ana.rojas\"}");
        when(service.find(TRAINER_USERNAME, null, null)).thenThrow(new WorkloadNotFoundException("Missing trainer"));
        listener.query(request, session);
        assertReply(404);
    }

    @Test
    void acknowledgesEmptySnapshotWithSubmittedCut() throws Exception {
        when(request.getText()).thenReturn("""
                {"rebuildId":"%s","cutoff":0,"snapshot":{"trainers":[],"trainings":[]}}
                """.formatted(operationId));
        listener.rebuild(request, session);
        verify(service).replaceProjection(any(), eq(operationId), eq(0L));
        assertThat(assertReply(200).path("body").path("rebuildId").stringValue()).isEqualTo(operationId.toString());
    }

    @Test
    void rejectsSnapshotConflict() throws Exception {
        when(request.getText()).thenReturn("""
                {"rebuildId":"%s","cutoff":0,"snapshot":{"trainers":[],"trainings":[]}}
                """.formatted(operationId));
        doThrow(new WorkloadConflictException("Stale snapshot"))
                .when(service).replaceProjection(any(), eq(operationId), eq(0L));
        listener.rebuild(request, session);
        assertReply(409);
    }

    private tools.jackson.databind.JsonNode assertReply(int status) throws Exception {
        var body = ArgumentCaptor.forClass(String.class);
        verify(session).createTextMessage(body.capture());
        verify(sent).setJMSCorrelationID("opaque-correlation");
        verify(producer).send(sent);
        var reply = json.readTree(body.getValue());
        assertThat(reply.path("status").intValue()).isEqualTo(status);
        return reply;
    }

    private String change(String duration) {
        return """
                {"operationId":"%s","sequence":1,"change":{"trainingId":17,"trainerUsername":"ana.rojas",
                "trainerFirstName":"Ana","trainerLastName":"Rojas","isActive":true,"trainingDate":"2026-10-20",
                "trainingDuration":%s,"actionType":"ADD"}}
                """.formatted(operationId, duration);
    }
}
