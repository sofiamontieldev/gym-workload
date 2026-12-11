
package com.epam.gym_workload.workload;

import com.epam.gym_workload.workload.WorkloadContract.Action;
import com.epam.gym_workload.workload.WorkloadContract.Change;
import com.epam.gym_workload.workload.WorkloadContract.ChangeOutcome;
import com.epam.gym_workload.workload.WorkloadContract.Profile;
import com.epam.gym_workload.workload.WorkloadContract.Snapshot;
import com.epam.gym_workload.workload.WorkloadContract.SnapshotTrainer;
import com.epam.gym_workload.workload.WorkloadContract.SnapshotTraining;
import com.epam.gym_workload.workload.WorkloadStore.Month;
import com.epam.gym_workload.workload.WorkloadStore.Projection;
import com.epam.gym_workload.workload.WorkloadStore.Trainer;
import com.epam.gym_workload.workload.WorkloadStore.Workout;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkloadServiceTest {

    private static final LocalDate DATE = LocalDate.of(2026, 10, 20);
    private static final String TRAINER_USERNAME = "ana.rojas";
    private static final Trainer TRAINER = new Trainer(TRAINER_USERNAME, "Ana", "Rojas", true, 5);
    private static final Profile PROFILE = new Profile("Ana", "Rojas", true, 5L);
    private final WorkloadStore store = mock(WorkloadStore.class);
    private final WorkloadService service = new WorkloadService(store, true);

    @Test
    void appliesAnaClassAndIgnoresTheSameOperation() {
        var id = UUID.randomUUID();
        var change = change(Action.ADD);
        when(store.projection()).thenReturn(new Projection(0, null, 0));
        assertThat(service.apply(id, change, 1L).changeInMinutes()).isEqualTo(45);
        var fingerprint = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(store).recordChange(eq(id), eq(17L), fingerprint.capture());
        verify(store).saveTrainer(new Trainer(TRAINER_USERNAME, "Ana", "Rojas", true, -1));
        verify(store).adjustMonth(TRAINER_USERNAME, DATE, 45);
        verify(store).advanceSequence(1);

        when(store.fingerprint(id)).thenReturn(Optional.of(fingerprint.getValue()));
        assertThat(service.apply(id, change, 1L).result()).isEqualTo(ChangeOutcome.ALREADY_APPLIED);
        assertThatThrownBy(() -> service.apply(id, change(Action.DELETE), 2L))
                .isInstanceOf(WorkloadConflictException.class);
    }

    @Test
    void lateAnaAddKeepsCancellationMarker() {
        var cancelled = new Workout(17L, TRAINER_USERNAME, DATE, 45, true);
        assertThat(service.apply(UUID.randomUUID(), change(Action.DELETE)).changeInMinutes()).isZero();
        verify(store).addWorkout(cancelled);

        when(store.workout(17L)).thenReturn(Optional.of(cancelled));
        assertThat(service.apply(UUID.randomUUID(), change(Action.ADD)).changeInMinutes()).isZero();
        verify(store, never()).adjustMonth(eq(TRAINER_USERNAME), eq(DATE), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void cancelsAnaClassAndRejectsConflictingTrainingDetails() {
        when(store.workout(17L)).thenReturn(Optional.of(new Workout(17L, TRAINER_USERNAME, DATE, 45, false)));
        assertThat(service.apply(UUID.randomUUID(), change(Action.DELETE)).changeInMinutes()).isEqualTo(-45);
        verify(store).cancel(17);
        verify(store).adjustMonth(TRAINER_USERNAME, DATE, -45);
        when(store.workout(17L)).thenReturn(Optional.of(new Workout(17L, TRAINER_USERNAME, DATE, 60, false)));
        assertThatThrownBy(() -> service.apply(UUID.randomUUID(), change(Action.ADD)))
                .isInstanceOf(WorkloadConflictException.class);
    }

    @Test
    void findsAnaMonthlyMinutesAndHours() {
        when(store.snapshotLoaded()).thenReturn(true);
        when(store.trainer(TRAINER_USERNAME)).thenReturn(Optional.of(TRAINER));
        when(store.months(TRAINER_USERNAME, DATE.withDayOfMonth(1), DATE.withDayOfMonth(1)))
                .thenReturn(List.of(new Month(DATE.withDayOfMonth(1), 165)));
        var report = service.find(TRAINER_USERNAME, 2026, 10);
        assertThat(report.status()).isEqualTo("ACTIVE");
        assertThat(report.periods()).singleElement().satisfies(period -> {
            assertThat(period.trainingDuration()).isEqualTo(165);
            assertThat(period.trainingHours()).isEqualByComparingTo(new BigDecimal("2.75"));
        });
        assertThat(service.find(TRAINER_USERNAME, 2025, null).periods()).isEmpty();
        assertThatThrownBy(() -> service.find("luz.castro", null, null))
                .isInstanceOf(WorkloadNotFoundException.class);
    }

    @Test
    void reservesAProfileOperationAcrossTrainersAndRejectsConflictingData() {
        UUID operation = UUID.randomUUID();
        when(store.projection()).thenReturn(new WorkloadStore.Projection(-1, null, 0));
        var fingerprint = org.mockito.ArgumentCaptor.forClass(String.class);
        assertThat(service.updateProfile(TRAINER_USERNAME, PROFILE, PROFILE.revision(), operation)).isTrue();
        verify(store).recordProfile(eq(operation), fingerprint.capture());
        when(store.fingerprint(operation)).thenReturn(Optional.of(fingerprint.getValue()));
        assertThat(service.updateProfile(TRAINER_USERNAME, PROFILE, PROFILE.revision(), operation)).isFalse();
        assertThatThrownBy(() -> service.updateProfile("luz.castro", new Profile("Luz", "Castro", true, 5L),
                5L, operation)).isInstanceOf(WorkloadConflictException.class);
    }

    @Test
    void validatesFiltersAndWaitsForInitialSnapshot() {
        assertThatThrownBy(() -> service.find(TRAINER_USERNAME, null, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.find(TRAINER_USERNAME, null, null)).isInstanceOf(WorkloadNotReadyException.class);
    }

    @Test
    void appliesOnlyNewProfileRevisionsForAna() {
        assertThat(service.updateProfile(TRAINER_USERNAME, PROFILE)).isTrue();
        verify(store).saveTrainer(TRAINER);

        when(store.trainer(TRAINER_USERNAME)).thenReturn(Optional.of(TRAINER));
        assertThat(service.updateProfile(TRAINER_USERNAME, new Profile("Ana", "Rojas", false, 4L))).isFalse();
        assertThat(service.updateProfile(TRAINER_USERNAME, PROFILE)).isFalse();
        assertThatThrownBy(() -> service.updateProfile(TRAINER_USERNAME, new Profile("Ana", "Rojas", false, 5L)))
                .isInstanceOf(WorkloadConflictException.class);
        when(store.projection()).thenReturn(new Projection(6, null, 6));
        assertThat(service.updateProfile(TRAINER_USERNAME, new Profile("Ana", "Rojas", false, 6L), 6L, null)).isFalse();
        assertThat(service.updateProfile(TRAINER_USERNAME, new Profile("Ana", "Rojas", false, 7L), 7L, null)).isFalse();
        verify(store).saveTrainer(new Trainer(TRAINER_USERNAME, "Ana", "Rojas", false, 7));
        verify(store).advanceSequence(7);
    }

    @Test
    void loadsEmptyCutAndKeepsAnaChangesWhenAcknowledgementIsLost() {
        var empty = new Snapshot(List.of(), List.of());
        var emptyId = UUID.randomUUID();
        when(store.projection()).thenReturn(new Projection(-1, null, 0));
        service.replaceProjection(empty, emptyId, 0);
        verify(store).markSnapshotLoaded(0, emptyId);

        var rebuildId = UUID.randomUUID();
        var snapshot = new Snapshot(List.of(new SnapshotTrainer(TRAINER_USERNAME, PROFILE)),
                List.of(new SnapshotTraining(17L, TRAINER_USERNAME, DATE, 45)));
        when(store.projection()).thenReturn(new Projection(0, emptyId.toString(), 5L));
        service.replaceProjection(snapshot, rebuildId, 5L);
        verify(store).addWorkout(new Workout(17L, TRAINER_USERNAME, DATE, 45, false));
        verify(store).markSnapshotLoaded(5L, rebuildId);

        when(store.projection()).thenReturn(new Projection(5L, rebuildId.toString(), 7L));
        service.replaceProjection(snapshot, rebuildId, 5L);
        assertThat(service.apply(UUID.randomUUID(), change(Action.DELETE), 5L).result())
                .isEqualTo(ChangeOutcome.ALREADY_APPLIED);
        assertThatThrownBy(() -> service.replaceProjection(snapshot, rebuildId, 6L))
                .isInstanceOf(WorkloadConflictException.class);
        assertThatThrownBy(() -> service.replaceProjection(snapshot, UUID.randomUUID(), 6L))
                .isInstanceOf(WorkloadConflictException.class);
        verify(store, never()).fingerprint(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void rejectsSnapshotWithDuplicateOrMissingAna() {
        var trainer = new SnapshotTrainer(TRAINER_USERNAME, PROFILE);
        var training = new SnapshotTraining(17L, TRAINER_USERNAME, DATE, 45);
        assertThatThrownBy(() -> service.replaceProjection(new Snapshot(List.of(trainer, trainer), List.of())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.replaceProjection(new Snapshot(List.of(), List.of(training))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.replaceProjection(new Snapshot(List.of(trainer), List.of(training, training))))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(store);
    }

    private static Change change(Action action) {
        return new Change(17L, TRAINER_USERNAME, "Ana", "Rojas", true, DATE, 45, action);
    }
}
