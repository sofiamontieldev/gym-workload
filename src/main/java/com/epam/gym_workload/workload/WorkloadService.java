package com.epam.gym_workload.workload;

import com.epam.gym_workload.workload.WorkloadContract.Action;
import com.epam.gym_workload.workload.WorkloadContract.Change;
import com.epam.gym_workload.workload.WorkloadContract.ChangeOutcome;
import com.epam.gym_workload.workload.WorkloadContract.ChangeResult;
import com.epam.gym_workload.workload.WorkloadContract.Period;
import com.epam.gym_workload.workload.WorkloadContract.Profile;
import com.epam.gym_workload.workload.WorkloadContract.Report;
import com.epam.gym_workload.workload.WorkloadContract.Snapshot;
import com.epam.gym_workload.workload.WorkloadStore.Trainer;
import com.epam.gym_workload.workload.WorkloadStore.Workout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
public class WorkloadService {

    private static final Logger log = LoggerFactory.getLogger(WorkloadService.class);
    private static final BigDecimal MINUTES_PER_HOUR = BigDecimal.valueOf(60);

    private final WorkloadStore store;
    private final boolean requireInitialSnapshot;

    WorkloadService(WorkloadStore store,
                    @Value("${gym.workload.require-initial-snapshot:false}") boolean requireInitialSnapshot) {
        this.store = store;
        this.requireInitialSnapshot = requireInitialSnapshot;
    }

    @Transactional
    public ChangeResult apply(UUID operationId, Change change) {
        return apply(operationId, change, null);
    }

    @Transactional
    public ChangeResult apply(UUID operationId, Change change, Long sequence) {
        store.lockProjection();
        if (covered(sequence)) {
            return new ChangeResult(change.trainingId(), change.actionType(), ChangeOutcome.ALREADY_APPLIED,
                    0, "This request was included in the snapshot.");
        }
        String fingerprint = fingerprint(change);
        var applied = store.fingerprint(operationId);
        if (applied.isPresent()) {
            if (!applied.get().equals(fingerprint)) {
                throw new WorkloadConflictException("Idempotency key already used for different data");
            }
            log.info("Workload action={} operationId={} result=duplicate", change.actionType(), operationId);
            return new ChangeResult(change.trainingId(), change.actionType(), ChangeOutcome.ALREADY_APPLIED,
                    0, "This request was already processed.");
        }

        if (store.trainer(change.trainerUsername()).isEmpty()) {
            store.saveTrainer(new Trainer(change.trainerUsername(), change.trainerFirstName(),
                    change.trainerLastName(), change.isActive(), -1));
        }

        boolean cancel = change.actionType() == Action.DELETE;
        Workout incoming = new Workout(change.trainingId(), change.trainerUsername(),
                change.trainingDate(), change.trainingDuration(), cancel);
        var prior = store.workout(incoming.id());
        int changeInMinutes = 0;
        if (prior.isEmpty()) {
            // A cancellation can arrive first. Keep its marker so a late ADD cannot restore it.
            store.addWorkout(incoming);
            if (!cancel) {
                changeInMinutes = incoming.minutes();
                store.adjustMonth(incoming.trainer(), incoming.date(), changeInMinutes);
            }
        } else {
            Workout existing = prior.get();
            if (!matches(existing, incoming)) {
                throw new WorkloadConflictException("Existing training has different workload details");
            }
            if (cancel && !existing.cancelled()) {
                store.cancel(existing.id());
                changeInMinutes = -existing.minutes();
                store.adjustMonth(existing.trainer(), existing.date(), changeInMinutes);
            }
        }

        store.recordChange(operationId, incoming.id(), fingerprint);
        if (sequence != null) {
            store.advanceSequence(sequence);
        }
        log.info("Workload action={} operationId={} trainingId={} result=processed",
                change.actionType(), operationId, incoming.id());
        if (changeInMinutes == 0) {
            return new ChangeResult(incoming.id(), change.actionType(), ChangeOutcome.NO_CHANGE,
                    0, "The request was recorded with a 0-minute change.");
        }
        return new ChangeResult(incoming.id(), change.actionType(), ChangeOutcome.APPLIED,
                changeInMinutes, String.format(Locale.ROOT, "The trainer's workload changed by %+d min.", changeInMinutes));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report find(String username, Integer year, Integer month) {
        if (year == null && month != null) {
            throw new ReportYearRequiredException();
        }
        if (requireInitialSnapshot && !store.snapshotLoaded()) {
            throw new WorkloadNotReadyException();
        }
        Trainer trainer = store.trainer(username)
                .orElseThrow(() -> new WorkloadNotFoundException("Trainer workload was not found"));
        LocalDate from = year == null ? null : LocalDate.of(year, month == null ? 1 : month, 1);
        LocalDate to = year == null ? null : LocalDate.of(year, month == null ? 12 : month, 1);

        List<Period> periods = store.months(username, from, to).stream()
                .map(value -> new Period(value.start().getYear(), value.start().getMonthValue(),
                        value.minutes(), BigDecimal.valueOf(value.minutes())
                                .divide(MINUTES_PER_HOUR, 2, RoundingMode.HALF_UP)))
                .toList();
        log.info("Workload action=query result=found periods={}", periods.size());
        return new Report(username, trainer.firstName(), trainer.lastName(),
                trainer.active() ? "ACTIVE" : "INACTIVE", "MINUTES", periods);
    }

    @Transactional
    public boolean updateProfile(String username, Profile profile) {
        return updateProfile(username, profile, null, null);
    }

    @Transactional
    public boolean updateProfile(String username, Profile profile, Long sequence, UUID operationId) {
        store.lockProjection();
        if (covered(sequence)) {
            return false;
        }
        String fingerprint = operationId == null ? null : fingerprint(List.of("PROFILE", username,
                profile.trainerFirstName(), profile.trainerLastName(), profile.isActive().toString(),
                profile.revision().toString()));
        if (operationId != null) {
            var applied = store.fingerprint(operationId);
            if (applied.isPresent()) {
                if (!applied.get().equals(fingerprint)) {
                    throw new WorkloadConflictException("Idempotency key already used for different data");
                }
                return false;
            }
        }
        var prior = store.trainer(username);
        Trainer requested = toTrainer(username, profile);
        boolean created = prior.isEmpty();
        if (created || prior.get().revision() < requested.revision()) {
            store.saveTrainer(requested);
        } else if (prior.get().revision() == requested.revision() && !prior.get().equals(requested)) {
            throw new WorkloadConflictException("Profile revision already used for different data");
        }
        if (operationId != null) {
            store.recordProfile(operationId, fingerprint);
        }
        if (sequence != null) {
            store.advanceSequence(sequence);
        }
        return created;
    }

    @Transactional
    public void replaceProjection(Snapshot snapshot) {
        replaceProjection(snapshot, null, -1);
    }

    @Transactional
    public void replaceProjection(Snapshot snapshot, UUID rebuildId, long cutoff) {
        validateSnapshot(snapshot);
        store.lockProjection();
        if (rebuildId != null) {
            var projection = store.projection();
            if (rebuildId.toString().equals(projection.rebuildId()) && cutoff != projection.cutoff()) {
                throw new WorkloadConflictException("Rebuild ID already used for a different cutoff");
            }
            if (cutoff == projection.cutoff()) {
                return;
            }
            if (cutoff < projection.cutoff() || cutoff < projection.latestSequence()) {
                throw new WorkloadConflictException("Snapshot cutoff precedes the current projection");
            }
        }
        store.clearProjection();
        snapshot.trainers().forEach(trainer ->
                store.saveTrainer(toTrainer(trainer.trainerUsername(), trainer.profile())));
        snapshot.trainings().forEach(training -> {
            store.addWorkout(new Workout(training.trainingId(), training.trainerUsername(),
                    training.trainingDate(), training.trainingDuration(), false));
            store.adjustMonth(training.trainerUsername(), training.trainingDate(), training.trainingDuration());
        });
        store.markSnapshotLoaded(cutoff, rebuildId);
        log.info("Workload action=rebuild result=applied trainers={} trainings={}",
                snapshot.trainers().size(), snapshot.trainings().size());
    }

    private boolean covered(Long sequence) {
        return sequence != null && sequence <= store.projection().cutoff();
    }

    private static void validateSnapshot(Snapshot snapshot) {
        Set<String> trainers = new HashSet<>();
        for (var trainer : snapshot.trainers()) {
            if (!trainers.add(trainer.trainerUsername())) {
                throw new IllegalArgumentException("Snapshot contains a duplicate trainer");
            }
        }
        Set<Long> trainings = new HashSet<>();
        for (var training : snapshot.trainings()) {
            if (!trainers.contains(training.trainerUsername()) || !trainings.add(training.trainingId())) {
                throw new IllegalArgumentException("Snapshot contains an unknown trainer or a duplicate training");
            }
        }
    }

    private static Trainer toTrainer(String username, Profile profile) {
        return new Trainer(username, profile.trainerFirstName(), profile.trainerLastName(),
                profile.isActive(), profile.revision());
    }

    private static boolean matches(Workout first, Workout second) {
        return first.trainer().equals(second.trainer()) && first.date().equals(second.date())
                && first.minutes() == second.minutes();
    }

    private static String fingerprint(Change value) {
        return fingerprint(List.of(value.trainingId().toString(), value.trainerUsername(),
                value.trainerFirstName(), value.trainerLastName(), value.isActive().toString(),
                value.trainingDate().toString(), value.trainingDuration().toString(), value.actionType().name()));
    }

    private static String fingerprint(List<String> fields) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String field : fields) {
                digest.update((field.length() + ":").getBytes(StandardCharsets.US_ASCII));
                digest.update(field.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
