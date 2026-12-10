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
            @NotNull(message = "Provide a training ID.")
            @Positive(message = "The training ID must be positive.") Long trainingId,
            @NotBlank(message = "Enter a trainer username.")
            @Size(max = 255, message = "The trainer username must contain no more than 255 characters.") String trainerUsername,
            @NotBlank(message = "Enter the first name of the trainer.")
            @Size(max = 255, message = "The first name must contain no more than 255 characters.") String trainerFirstName,
            @NotBlank(message = "Enter the last name of the trainer.")
            @Size(max = 255, message = "The last name must contain no more than 255 characters.") String trainerLastName,
            @NotNull(message = "Indicate whether the trainer is active.") Boolean isActive,
            @NotNull(message = "Choose a date for the class.") LocalDate trainingDate,
            @NotNull(message = "Enter the training duration in minutes.")
            @Positive(message = "Training duration must be at least 1 minute.") Integer trainingDuration,
            @NotNull(message = "Choose whether to add or cancel the class.") Action actionType) {
    }

    public enum ChangeOutcome {
        APPLIED, ALREADY_APPLIED, NO_CHANGE
    }

    public record ChangeResult(long trainingId, Action actionType, ChangeOutcome result,
                               int changeInMinutes, String message) {
    }

    public record Profile(
            @NotBlank(message = "Enter the first name of the trainer.")
            @Size(max = 255, message = "The first name must contain no more than 255 characters.") String trainerFirstName,
            @NotBlank(message = "Enter the last name of the trainer.")
            @Size(max = 255, message = "The last name must contain no more than 255 characters.") String trainerLastName,
            @NotNull(message = "Indicate whether the trainer is active.") Boolean isActive,
            @NotNull(message = "Provide a profile revision.")
            @PositiveOrZero(message = "The profile revision must be zero or greater.") Long revision) {
    }

    public record SnapshotTrainer(
            @NotBlank(message = "Enter a trainer username.")
            @Size(max = 255, message = "The trainer username must contain no more than 255 characters.") String trainerUsername,
            @NotNull(message = "Provide the trainer profile.") @Valid Profile profile) {
    }

    public record SnapshotTraining(
            @NotNull(message = "Provide a training ID.")
            @Positive(message = "The training ID must be positive.") Long trainingId,
            @NotBlank(message = "Enter a trainer username.")
            @Size(max = 255, message = "The trainer username must contain no more than 255 characters.") String trainerUsername,
            @NotNull(message = "Choose a date for the class.") LocalDate trainingDate,
            @NotNull(message = "Enter the training duration in minutes.")
            @Positive(message = "Training duration must be at least 1 minute.") Integer trainingDuration) {
    }

    public record Snapshot(
            @NotNull(message = "Provide the list of trainers.")
            List<@NotNull(message = "Provide a trainer for this entry.") @Valid SnapshotTrainer> trainers,
            @NotNull(message = "Provide the list of classes.")
            List<@NotNull(message = "Provide a class for this entry.") @Valid SnapshotTraining> trainings) {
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
