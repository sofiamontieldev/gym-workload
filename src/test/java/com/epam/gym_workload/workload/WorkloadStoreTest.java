
package com.epam.gym_workload.workload;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkloadStoreTest {

    private static final String ANA = "ana.rojas";
    private static final LocalDate DATE = LocalDate.of(2026, 10, 20);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final WorkloadStore store = new WorkloadStore(jdbc);

    @Test
    void readsProjectionStateAndPersistsTheCut() throws Exception {
        UUID rebuildId = UUID.randomUUID();
        ResultSet row = mock(ResultSet.class);
        when(row.getLong(1)).thenReturn(18L);
        when(row.getString(2)).thenReturn(rebuildId.toString());
        when(row.getLong(3)).thenReturn(19L);
        when(jdbc.queryForObject(anyString(), org.mockito.ArgumentMatchers.<RowMapper<WorkloadStore.Projection>>any()))
                .thenAnswer(call -> call.<RowMapper<WorkloadStore.Projection>>getArgument(1).mapRow(row, 0));
        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(true);
        store.lockProjection();
        assertThat(store.projection()).isEqualTo(new WorkloadStore.Projection(18, rebuildId.toString(), 19));
        assertThat(store.snapshotLoaded()).isTrue();
        store.markSnapshotLoaded(20, rebuildId);
        store.advanceSequence(21);
        verify(jdbc).queryForObject("select id from workload_lock where id = 1 for update", Integer.class);
        verify(jdbc).update("""
                update workload_lock set snapshot_loaded = true, snapshot_cutoff = ?, snapshot_id = ?,
                    latest_sequence = ? where id = 1
                """, 20L, rebuildId.toString(), 20L);
    }

    @Test
    void recordsAndReadsAnaOperationIdsAsPortableText() throws Exception {
        UUID operationId = UUID.randomUUID();
        ResultSet row = mock(ResultSet.class);
        when(row.getString(1)).thenReturn("fingerprint");
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<String>>any(), eq(operationId.toString())))
                .thenAnswer(call -> List.of(call.<RowMapper<String>>getArgument(1).mapRow(row, 0)));
        assertThat(store.fingerprint(operationId)).contains("fingerprint");
        store.recordChange(operationId, 17, "fingerprint");
        verify(jdbc).update("insert into workload_change values (?, ?, ?)", operationId.toString(), 17L, "fingerprint");
    }

    @Test
    void writesAndLoadsAnaTrainerAndWorkouts() throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getString("username")).thenReturn(ANA);
        when(row.getString("first_name")).thenReturn("Ana");
        when(row.getString("last_name")).thenReturn("Rojas");
        when(row.getBoolean("active")).thenReturn(true);
        when(row.getLong("revision")).thenReturn(5L);
        when(row.getLong("training_id")).thenReturn(17L);
        when(row.getString("trainer_username")).thenReturn(ANA);
        when(row.getObject("training_date", LocalDate.class)).thenReturn(DATE);
        when(row.getInt("minutes")).thenReturn(45);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<WorkloadStore.Trainer>>any(), eq(ANA)))
                .thenAnswer(call -> List.of(call.<RowMapper<WorkloadStore.Trainer>>getArgument(1).mapRow(row, 0)));
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<WorkloadStore.Workout>>any(), eq(17L)))
                .thenAnswer(call -> List.of(call.<RowMapper<WorkloadStore.Workout>>getArgument(1).mapRow(row, 0)));
        var trainer = new WorkloadStore.Trainer(ANA, "Ana", "Rojas", true, 5);
        var workout = new WorkloadStore.Workout(17, ANA, DATE, 45, false);
        store.saveTrainer(trainer);
        store.addWorkout(workout);
        store.cancel(workout.id());
        assertThat(store.trainer(ANA)).contains(trainer);
        assertThat(store.workout(17L)).contains(workout);
        verify(jdbc).update("insert into workload_trainer values (?, ?, ?, ?, ?)", ANA, "Ana", "Rojas", true, 5L);
        verify(jdbc).update("insert into workload_training values (?, ?, ?, ?, ?)", 17L, ANA, DATE, 45, false);
        verify(jdbc).update("update workload_training set cancelled = true where training_id = ?", 17L);
    }

    @Test
    void persistsAndFiltersAnaMonthlyTotal() throws Exception {
        LocalDate month = DATE.withDayOfMonth(1);
        ResultSet row = mock(ResultSet.class);
        when(row.getObject("month_start", LocalDate.class)).thenReturn(month);
        when(row.getLong("minutes")).thenReturn(165L);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<WorkloadStore.Month>>any(),
                eq(ANA), eq(month), eq(month)))
                .thenAnswer(call -> List.of(call.<RowMapper<WorkloadStore.Month>>getArgument(1).mapRow(row, 0)));
        assertThat(store.months(ANA, month, month)).containsExactly(new WorkloadStore.Month(month, 165));
        assertThat(store.months(ANA, null, null)).isEmpty();
        store.adjustMonth(ANA, DATE, 45);
        verify(jdbc).update("insert into workload_month values (?, ?, ?)", ANA, month, 45L);
    }

    @Test
    void clearsChildrenBeforeDeletingAnaTrainer() {
        store.clearProjection();
        var ordered = org.mockito.Mockito.inOrder(jdbc);
        ordered.verify(jdbc).update("delete from workload_change");
        ordered.verify(jdbc).update("delete from workload_month");
        ordered.verify(jdbc).update("delete from workload_training");
        ordered.verify(jdbc).update("delete from workload_trainer");
    }
}
