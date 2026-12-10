package com.epam.gym_workload.api;

import com.epam.gym_workload.workload.WorkloadContract.Change;
import com.epam.gym_workload.workload.WorkloadContract.ChangeResult;
import com.epam.gym_workload.workload.WorkloadContract.Profile;
import com.epam.gym_workload.workload.WorkloadContract.Report;
import com.epam.gym_workload.workload.WorkloadContract.Snapshot;
import com.epam.gym_workload.workload.WorkloadService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "gym.workload.http.enabled", matchIfMissing = true, havingValue = "true")
@SecurityRequirement(name = "serviceJwt")
public class WorkloadController {

    private final WorkloadService service;

    public WorkloadController(WorkloadService service) {
        this.service = service;
    }

    @PostMapping("/api/v1/trainer-workload-changes")
    @Operation(summary = "Apply or deduplicate a training addition or cancellation")
    @ApiResponse(responseCode = "200", description = "Change outcome and how many minutes were added or removed")
    @ApiResponse(responseCode = "400", description = "Invalid request or missing operation ID")
    @ApiResponse(responseCode = "409", description = "Operation ID or training details conflict")
    public ResponseEntity<ChangeResult> apply(
            @RequestHeader("Idempotency-Key") UUID operationId,
            @Valid @RequestBody Change change) {
        return ResponseEntity.ok(service.apply(operationId, change));
    }

    @GetMapping("/api/v1/reports/trainers/{trainerUsername}/workload")
    @Operation(summary = "Return a trainer's workload by calendar year and month")
    @ApiResponse(responseCode = "404", description = "Trainer workload not found")
    @ApiResponse(responseCode = "503", description = "Workload is waiting for the training schedule from CRM")
    public Report find(
            @PathVariable @NotBlank(message = "Enter a trainer username.")
            @Size(max = 255, message = "The trainer username must contain no more than 255 characters.") String trainerUsername,
            @RequestParam(required = false) @Min(value = 1, message = "Choose a year between 1 and 9999.")
            @Max(value = 9999, message = "Choose a year between 1 and 9999.") Integer year,
            @RequestParam(required = false) @Min(value = 1, message = "Choose a month between 1 and 12.")
            @Max(value = 12, message = "Choose a month between 1 and 12.") Integer month) {
        return service.find(trainerUsername, year, month);
    }

    @PutMapping("/api/v1/trainers/{trainerUsername}/workload-profile")
    @Operation(summary = "Update trainer information without changing monthly duration")
    @ApiResponse(responseCode = "200", description = "Existing profile updated or revision already processed")
    @ApiResponse(responseCode = "201", description = "Profile created")
    public ResponseEntity<Void> updateProfile(
            @PathVariable @NotBlank(message = "Enter a trainer username.")
            @Size(max = 255, message = "The trainer username must contain no more than 255 characters.") String trainerUsername,
            @Valid @RequestBody Profile profile) {
        boolean created = service.updateProfile(trainerUsername, profile);
        return ResponseEntity.status(created ? HttpStatus.CREATED : HttpStatus.OK).build();
    }

    @PostMapping("/api/v1/trainer-workload-snapshots")
    @Operation(summary = "Replace the in-memory projection from a consistent CRM snapshot")
    public ResponseEntity<Void> rebuild(@Valid @RequestBody Snapshot snapshot) {
        service.replaceProjection(snapshot);
        return ResponseEntity.ok().build();
    }
}
