package dk.pop.status.temp.repository;

import dk.pop.status.temp.domain.ScriptCheck;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Repository
public class ScriptCheckRepository {
    private final JdbcClient jdbc;

    public ScriptCheckRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Map<Long, ScriptCheck> findAllByServiceId() {
        return jdbc.sql("SELECT * FROM script_checks")
                .query((row, index) -> {
                    Timestamp checked = row.getTimestamp("last_checked_at");
                    return new ScriptCheck(row.getLong("service_id"), row.getString("script_key"),
                            row.getInt("interval_seconds"), row.getBoolean("enabled"), row.getString("revision"),
                            checked == null ? null : checked.toInstant(), row.getObject("last_exit_ok", Boolean.class),
                            row.getString("last_message"));
                }).list().stream().collect(Collectors.toMap(ScriptCheck::serviceId, Function.identity()));
    }

    public void add(long serviceId, String scriptKey, int intervalSeconds, boolean enabled) {
        jdbc.sql("INSERT INTO script_checks (service_id, script_key, interval_seconds, enabled, revision) VALUES (?, ?, ?, ?, ?)")
                .params(serviceId, scriptKey, intervalSeconds, enabled, UUID.randomUUID().toString()).update();
    }

    public boolean setEnabled(ScriptCheck check, boolean enabled) {
        // Keep the last result when paused. Starting again creates a fresh schedule.
        return jdbc.sql("""
                UPDATE script_checks
                SET enabled = ?, revision = ?,
                    last_checked_at = CASE WHEN ? THEN NULL ELSE last_checked_at END,
                    last_exit_ok = CASE WHEN ? THEN NULL ELSE last_exit_ok END,
                    last_message = CASE WHEN ? THEN NULL ELSE last_message END
                WHERE service_id = ? AND revision = ?
                """).params(enabled, UUID.randomUUID().toString(), enabled, enabled, enabled, check.serviceId(), check.revision())
                .update() == 1;
    }

    public void delete(long serviceId) {
        jdbc.sql("DELETE FROM script_checks WHERE service_id = ?").param(serviceId).update();
    }

    public boolean isActive(ScriptCheck check) {
        return jdbc.sql("SELECT 1 FROM script_checks WHERE service_id = ? AND enabled = TRUE AND revision = ?")
                .params(check.serviceId(), check.revision()).query(Integer.class).optional().isPresent();
    }

    public boolean recordResult(ScriptCheck check, Instant startedAt, boolean passed, String message) {
        return jdbc.sql("""
                UPDATE script_checks SET last_checked_at = ?, last_exit_ok = ?, last_message = ?
                WHERE service_id = ? AND enabled = TRUE AND revision = ?
                """).params(Timestamp.from(startedAt), passed, message, check.serviceId(), check.revision()).update() == 1;
    }
}
