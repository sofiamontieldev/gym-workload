
package com.epam.gym_workload.messaging;

import com.epam.gym_workload.workload.WorkloadConflictException;
import com.epam.gym_workload.workload.WorkloadContract.Change;
import com.epam.gym_workload.workload.WorkloadContract.Profile;
import com.epam.gym_workload.workload.WorkloadContract.Snapshot;
import com.epam.gym_workload.workload.WorkloadNotFoundException;
import com.epam.gym_workload.workload.WorkloadNotReadyException;
import com.epam.gym_workload.workload.WorkloadService;
import jakarta.jms.InvalidDestinationException;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import jakarta.jms.Queue;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jms.annotation.JmsListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

@Component
@ConditionalOnProperty(name = "gym.messaging.enabled", havingValue = "true")
class WorkloadListener {

    private static final Logger log = LoggerFactory.getLogger(WorkloadListener.class);

    private final WorkloadService service;
    private final Validator validator;
    private final ObjectMapper json;

    WorkloadListener(WorkloadService service, Validator validator, ObjectMapper json) {
        this.service = service;
        this.validator = validator;
        this.json = json;
    }

    @JmsListener(destination = "${gym.messaging.workload-changes-queue:workload.changes}")
    public void change(Message message, Session session) throws JMSException {
        String source = ((Queue) message.getJMSDestination()).getQueueName();
        UUID operationId = null;
        try {
            var request = read(message, Command.class);
            operationId = request.operationId();
            if (!valid(request) || !request.hasOneBody()) {
                quarantine(message, session, source, operationId, "INVALID_FIELDS");
                return;
            }
            if (request.change() != null) {
                service.apply(operationId, request.change(), request.sequence());
            } else {
                service.updateProfile(request.trainerUsername(), request.profile(), request.sequence(), operationId);
            }
            log.info("JMS queue={} operationId={} result=processed attempt={}", source, operationId, attempt(message));
        } catch (JacksonException exception) {
            quarantine(message, session, source, operationId, "INVALID_JSON");
        } catch (WorkloadConflictException exception) {
            quarantine(message, session, source, operationId, "CONFLICT");
        } catch (RuntimeException exception) {
            log.warn("JMS queue={} operationId={} result=retry attempt={} reason=PROCESSING_FAILURE",
                    source, operationId, attempt(message));
            throw new IllegalStateException("PROCESSING_FAILURE");
        }
    }

    @JmsListener(destination = "${gym.messaging.workload-queries-queue:workload.queries}")
    public void query(Message message, Session session) throws JMSException {
        Reply reply;
        try {
            var request = read(message, Query.class);
            reply = valid(request)
                    ? new Reply(200, service.find(request.trainerUsername(), request.year(), request.month()))
                    : new Reply(400, null);
        } catch (JacksonException | IllegalArgumentException exception) {
            reply = new Reply(400, null);
        } catch (WorkloadNotFoundException exception) {
            reply = new Reply(404, null);
        } catch (WorkloadNotReadyException | DataAccessException | TransactionException exception) {
            reply = new Reply(503, null);
        }
        reply(message, session, reply);
    }

    @JmsListener(destination = "${gym.messaging.workload-rebuild-queue:workload.rebuild}")
    public void rebuild(Message message, Session session) throws JMSException {
        if (message.getJMSReplyTo() == null) {
            return;
        }
        Reply reply;
        try {
            var request = read(message, Rebuild.class);
            if (!valid(request)) {
                reply = new Reply(400, null);
            } else {
                service.replaceProjection(request.snapshot(), request.rebuildId(), request.cutoff());
                reply = new Reply(200, new Cut(request.rebuildId(), request.cutoff()));
            }
        } catch (JacksonException | IllegalArgumentException exception) {
            reply = new Reply(400, null);
        } catch (WorkloadConflictException exception) {
            reply = new Reply(409, null);
        } catch (DataAccessException | TransactionException exception) {
            reply = new Reply(503, null);
        }
        reply(message, session, reply);
    }

    private <T> T read(Message message, Class<T> type) throws JMSException {
        return message instanceof TextMessage text ? json.readValue(text.getText(), type) : null;
    }

    private boolean valid(Object request) {
        return request != null && validator.validate(request).isEmpty();
    }

    private void quarantine(Message message, Session session, String source, UUID operationId, String reason)
            throws JMSException {
        TextMessage rejected = session.createTextMessage(message instanceof TextMessage text ? text.getText() : null);
        rejected.setStringProperty("originalQueue", source);
        rejected.setStringProperty("failureReason", reason);
        rejected.setStringProperty("originalMessageId", message.getJMSMessageID());
        rejected.setIntProperty("originalDeliveryCount", attempt(message));
        if (operationId != null) {
            rejected.setStringProperty("operationId", operationId.toString());
        }
        try (var producer = session.createProducer(session.createQueue("DLQ." + source))) {
            producer.send(rejected);
        }
        log.warn("JMS queue={} operationId={} messageId={} result=quarantined attempt={} reason={}",
                source, operationId, message.getJMSMessageID(), attempt(message), reason);
    }

    private void reply(Message request, Session session, Reply reply) throws JMSException {
        var destination = request.getJMSReplyTo();
        if (destination == null) {
            return;
        }
        var message = session.createTextMessage(json.writeValueAsString(reply));
        message.setJMSCorrelationID(request.getJMSCorrelationID());
        try (var producer = session.createProducer(destination)) {
            producer.send(message);
            log.info("JMS queue={} messageId={} status={}", request.getJMSDestination(),
                    request.getJMSMessageID(), reply.status());
        } catch (InvalidDestinationException exception) {
            log.info("JMS messageId={} reason=REPLY_DESTINATION_GONE", request.getJMSMessageID());
        }
    }

    private static int attempt(Message message) throws JMSException {
        return message.getIntProperty("JMSXDeliveryCount");
    }

    record Command(@NotNull UUID operationId, @NotNull @Positive Long sequence, @Valid Change change,
                   @Size(max = 255) String trainerUsername, @Valid Profile profile) {
        boolean hasOneBody() {
            if (change != null) {
                return trainerUsername == null && profile == null;
            }
            return trainerUsername != null && !trainerUsername.isBlank()
                    && profile != null && sequence.equals(profile.revision());
        }
    }

    record Query(@NotBlank @Size(max = 255) String trainerUsername,
                 @Min(1) @Max(9999) Integer year, @Min(1) @Max(12) Integer month) {
    }

    record Rebuild(@NotNull UUID rebuildId, @NotNull @PositiveOrZero Long cutoff, @NotNull @Valid Snapshot snapshot) {
    }

    record Cut(UUID rebuildId, long cutoff) {
    }

    record Reply(int status, Object body) {
    }
}
