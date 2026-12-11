
package com.epam.gym_workload.api;

import com.epam.gym_workload.workload.WorkloadConflictException;
import com.epam.gym_workload.workload.WorkloadContract.Action;
import com.epam.gym_workload.workload.WorkloadContract.Change;
import com.epam.gym_workload.workload.WorkloadContract.ChangeOutcome;
import com.epam.gym_workload.workload.WorkloadContract.ChangeResult;
import com.epam.gym_workload.workload.WorkloadContract.Profile;
import com.epam.gym_workload.workload.WorkloadContract.Report;
import com.epam.gym_workload.workload.WorkloadContract.Snapshot;
import com.epam.gym_workload.workload.WorkloadNotFoundException;
import com.epam.gym_workload.workload.WorkloadService;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkloadApiTest {

    private static final String TRAINER_USERNAME = "ana.rojas";
    private final WorkloadService service = mock(WorkloadService.class);
    private final WorkloadController controller = new WorkloadController(service);

    @Test
    void exposesAnaResultsInStandaloneMode() {
        UUID operationId = UUID.randomUUID();
        var change = new Change(12L, TRAINER_USERNAME, "Ana", "Rojas", true, LocalDate.of(2026, 10, 20), 45, Action.ADD);
        var result = new ChangeResult(12, Action.ADD, ChangeOutcome.APPLIED, 45, "Applied");
        when(service.apply(operationId, change)).thenReturn(result);
        assertThat(controller.apply(operationId, change).getBody()).isEqualTo(result);

        var report = new Report(TRAINER_USERNAME, "Ana", "Rojas", "ACTIVE", "MINUTES", List.of());
        when(service.find(TRAINER_USERNAME, 2026, 10)).thenReturn(report);
        assertThat(controller.find(TRAINER_USERNAME, 2026, 10)).isSameAs(report);

        var profile = new Profile("Ana", "Rojas", true, 1L);
        when(service.updateProfile(TRAINER_USERNAME, profile)).thenReturn(true, false);
        assertThat(controller.updateProfile(TRAINER_USERNAME, profile).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(controller.updateProfile(TRAINER_USERNAME, profile).getStatusCode()).isEqualTo(HttpStatus.OK);

        var snapshot = new Snapshot(List.of(), List.of());
        assertThat(controller.rebuild(snapshot).getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(service).replaceProjection(snapshot);
    }

    @Test
    void identifiesAnaInvalidRequestFieldsInStandaloneHttpResponses() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new WorkloadErrors()).build();
        String report = "/api/v1/reports/trainers/ana.rojas/workload";
        String changes = "/api/v1/trainer-workload-changes";

        mvc.perform(get(report).param("year", "2026").param("month", "13"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Choose a month between 1 and 12."))
                .andExpect(jsonPath("$.errors[0].field").value("month"))
                .andExpect(jsonPath("$.errors[0].code").value("Max"))
                .andExpect(jsonPath("$.errors[0].message").value("month exceeds the allowed maximum."));

        mvc.perform(get(report).param("year", "private.fixture.value"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("year"))
                .andExpect(jsonPath("$.errors[0].code").value("TypeMismatch"))
                .andExpect(jsonPath("$.errors[0].message").value("year could not be converted to its declared type."));

        when(service.find(TRAINER_USERNAME, null, 10))
                .thenThrow(new com.epam.gym_workload.workload.ReportYearRequiredException());
        mvc.perform(get(report).param("month", "10"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Provide a year when filtering by month."))
                .andExpect(jsonPath("$.errors[0].field").value("year"));

        mvc.perform(post(changes).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("Idempotency-Key"))
                .andExpect(jsonPath("$.errors[0].code").value("Required"))
                .andExpect(jsonPath("$.errors[0].message").value("Idempotency-Key is a required request header."));

        mvc.perform(post(changes).contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", UUID.randomUUID())
                        .content("""
                                {"trainingId":12,"trainerUsername":"ana.rojas","trainerFirstName":"Ana",
                                 "trainerLastName":"Rojas","isActive":true,"trainingDate":"2026-10-20",
                                 "trainingDuration":0,"actionType":"ADD"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Training duration must be at least 1 minute."))
                .andExpect(jsonPath("$.errors[0].field").value("trainingDuration"))
                .andExpect(jsonPath("$.errors[0].code").value("Positive"))
                .andExpect(jsonPath("$.errors[0].message").value("trainingDuration must be greater than 0."));
    }

    @Test
    void mapsStandaloneErrorsToPublicStatusAndSafeDetails() {
        var errors = new WorkloadErrors();
        assertThat(errors.invalidRequest(new IllegalArgumentException("sensitive")).getStatus()).isEqualTo(400);
        assertThat(errors.invalidArguments(new IllegalArgumentException("year is required")).getDetail())
                .isEqualTo("year is required");
        assertThat(errors.conflict(new WorkloadConflictException("Conflict")).getStatus()).isEqualTo(409);
        assertThat(errors.notFound(new WorkloadNotFoundException("Missing trainer")).getStatus()).isEqualTo(404);
        assertThat(errors.unavailable(new TransientDataAccessResourceException("sensitive")).getDetail())
                .isEqualTo("Workload data is temporarily unavailable. Try again shortly.");
        assertThat(errors.waitingForSnapshot().getStatus()).isEqualTo(503);
    }

    @Test
    void correlatesStandaloneSuccessAndErrorAndClearsRequestContext() throws Exception {
        var filter = new WorkloadTransactionFilter();
        var request = new MockHttpServletRequest("GET", "/api/v1/reports/trainers/ana.rojas/workload");
        request.addHeader(WorkloadTransactionFilter.HEADER, "external-id");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (incoming, outgoing) -> {
            assertThat(WorkloadTransactionFilter.currentId()).isEqualTo("external-id");
            assertThat(UUID.fromString(org.slf4j.MDC.get("logTransactionId"))).isNotNull();
        });
        assertThat(response.getHeader(WorkloadTransactionFilter.HEADER)).isEqualTo("external-id");
        assertThat(WorkloadTransactionFilter.currentId()).isNull();

        var invalid = new MockHttpServletRequest("GET", "/");
        invalid.addHeader(WorkloadTransactionFilter.HEADER, "bad id");
        var rejected = new MockHttpServletResponse();
        filter.doFilter(invalid, rejected, (incoming, outgoing) -> rejected.setStatus(400));
        assertThat(UUID.fromString(rejected.getHeader(WorkloadTransactionFilter.HEADER))).isNotNull();
        assertThat(WorkloadTransactionFilter.currentId()).isNull();
    }

    @Test
    void standaloneWithoutAServiceKeyRejectsTokens() throws Exception {
        var decoder = new WorkloadSecurity().workloadJwtDecoder("");
        assertThatThrownBy(() -> decoder.decode("opaque-placeholder"))
                .isInstanceOf(BadJwtException.class);
    }
}
