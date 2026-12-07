package com.epam.gym_workload.workload;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public final class WorkloadContract {

    private WorkloadContract() {
    }

    public enum Action {
        ADD, DELETE
    }

    public record Change(
            @NotNull @Positive Long trainingId,
            @NotBlank @Size(max = 255) String trainerUsername,
            @NotBlank @Size(max = 255) String trainerFirstName,
            @NotBlank @Size(max = 255) String trainerLastName,
            @NotNull Boolean isActive,
            @NotNull LocalDate trainingDate,
            @NotNull @Positive Integer trainingDuration,
            @NotNull Action actionType) {
    }

    public enum ChangeOutcome {
        APPLIED, ALREADY_APPLIED, NO_CHANGE
    }

    public record ChangeResult(long trainingId, Action actionType, ChangeOutcome result,
                               int changeInMinutes, String message) {
    }

    public record Profile(
            @NotBlank @Size(max = 255) String trainerFirstName,
            @NotBlank @Size(max = 255) String trainerLastName,
            @NotNull Boolean isActive,
            @NotNull @PositiveOrZero Long revision) {
    }

    public record SnapshotTrainer(
            @NotBlank @Size(max = 255) String trainerUsername,
            @NotNull @Valid Profile profile) {
    }

    public record SnapshotTraining(
            @NotNull @Positive Long trainingId,
            @NotBlank @Size(max = 255) String trainerUsername,
            @NotNull LocalDate trainingDate,
            @NotNull @Positive Integer trainingDuration) {
    }

    public record Snapshot(
            @NotNull List<@NotNull @Valid SnapshotTrainer> trainers,
            @NotNull List<@NotNull @Valid SnapshotTraining> trainings) {
    }

    public record Report(
            String trainerUsername,
            String firstName,
            String lastName,
            String status,
            String unit,
            List<Period> periods) {
    }

    public record Period(int year, int month, long trainingDuration, BigDecimal trainingHours) {
    }
}
