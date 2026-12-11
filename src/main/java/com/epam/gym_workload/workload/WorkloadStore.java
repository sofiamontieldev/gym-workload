package com.epam.gym_workload.workload;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class WorkloadStore {

    private static final RowMapper<Workout> WORKOUT = (row, number) -> new Workout(
            row.getLong("training_id"), row.getString("trainer_username"),
            row.getObject("training_date", LocalDate.class), row.getInt("minutes"),
            row.getBoolean("cancelled"));

    private static final RowMapper<Month> MONTH = (row, number) ->
            new Month(row.getObject("month_start", LocalDate.class), row.getLong("minutes"));

    private final JdbcTemplate jdbc;

    WorkloadStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void lockProjection() {
        // A single database lock serializes writes, including a complete snapshot replacement.
        jdbc.queryForObject("select id from workload_lock where id = 1 for update", Integer.class);
    }

    boolean snapshotLoaded() {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select snapshot_loaded from workload_lock where id = 1", Boolean.class));
    }

    Projection projection() {
        return jdbc.queryForObject("""
                select snapshot_cutoff, snapshot_id, latest_sequence from workload_lock where id = 1
                """, (row, number) -> new Projection(row.getLong(1), row.getString(2), row.getLong(3)));
    }

    void markSnapshotLoaded(long cutoff, UUID rebuildId) {
        jdbc.update("""
                update workload_lock set snapshot_loaded = true, snapshot_cutoff = ?, snapshot_id = ?,
                    latest_sequence = ? where id = 1
                """, cutoff, rebuildId == null ? null : rebuildId.toString(), Math.max(0, cutoff));
    }

    void advanceSequence(long sequence) {
        jdbc.update("update workload_lock set latest_sequence = ? where id = 1 and latest_sequence < ?",
                sequence, sequence);
    }

    record Projection(long cutoff, String rebuildId, long latestSequence) {
    }

    Optional<String> fingerprint(UUID operationId) {
        return jdbc.query("""
                select payload_hash from workload_change where operation_id = ?
                union all
                select payload_hash from workload_profile_operation where operation_id = ?
                """, (row, number) -> row.getString(1), operationId.toString(), operationId.toString())
                .stream().findFirst();
    }

    void recordChange(UUID operationId, long trainingId, String fingerprint) {
        jdbc.update("insert into workload_change values (?, ?, ?)", operationId.toString(), trainingId, fingerprint);
    }

    void recordProfile(UUID operationId, String fingerprint) {
        jdbc.update("insert into workload_profile_operation values (?, ?)", operationId.toString(), fingerprint);
    }

    Optional<Trainer> trainer(String username) {
        return jdbc.query("select * from workload_trainer where username = ?",
                (row, number) -> new Trainer(row.getString("username"), row.getString("first_name"),
                        row.getString("last_name"), row.getBoolean("active"), row.getLong("revision")),
                username).stream().findFirst();
    }

    void saveTrainer(Trainer trainer) {
        int updated = jdbc.update("""
                update workload_trainer set first_name = ?, last_name = ?, active = ?, revision = ?
                where username = ?
                """, trainer.firstName(), trainer.lastName(), trainer.active(), trainer.revision(), trainer.username());
        if (updated == 0) {
            jdbc.update("insert into workload_trainer values (?, ?, ?, ?, ?)",
                    trainer.username(), trainer.firstName(), trainer.lastName(), trainer.active(), trainer.revision());
        }
    }

    Optional<Workout> workout(long trainingId) {
        return jdbc.query("select * from workload_training where training_id = ?",
                WORKOUT, trainingId).stream().findFirst();
    }

    void addWorkout(Workout workout) {
        jdbc.update("insert into workload_training values (?, ?, ?, ?, ?)",
                workout.id(), workout.trainer(), workout.date(), workout.minutes(), workout.cancelled());
    }

    void cancel(long trainingId) {
        jdbc.update("update workload_training set cancelled = true where training_id = ?", trainingId);
    }

    void adjustMonth(String username, LocalDate date, long minutes) {
        LocalDate monthStart = date.withDayOfMonth(1);
        int changed = jdbc.update("""
                update workload_month set minutes = minutes + ?
                where trainer_username = ? and month_start = ?
                """, minutes, username, monthStart);
        if (changed == 0) {
            jdbc.update("insert into workload_month values (?, ?, ?)", username, monthStart, minutes);
        }
    }

    List<Month> months(String username, LocalDate from, LocalDate to) {
        String query = "select month_start, minutes from workload_month where trainer_username = ?";
        if (from == null) {
            return jdbc.query(query + " order by month_start", MONTH, username);
        }
        return jdbc.query(query + " and month_start between ? and ? order by month_start", MONTH,
                username, from, to);
    }

    void clearProjection() {
        jdbc.update("delete from workload_change");
        jdbc.update("delete from workload_profile_operation");
        jdbc.update("delete from workload_month");
        jdbc.update("delete from workload_training");
        jdbc.update("delete from workload_trainer");
    }

    record Trainer(String username, String firstName, String lastName, boolean active, long revision) {
    }

    record Workout(long id, String trainer, LocalDate date, int minutes, boolean cancelled) {
    }

    record Month(LocalDate start, long minutes) {
    }
}
