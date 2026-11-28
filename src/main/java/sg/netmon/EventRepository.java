package sg.netmon;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@Repository
public class EventRepository {

    public record EventRow(
            long id,
            Instant startedAt,
            Instant endedAt,
            String layer,
            Double peakP95,
            double peakLoss,
            String snapshot
    ) {}

    private final JdbcTemplate jdbc;

    public EventRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long openEvent(String layer, Double peakP95, double peakLoss, String snapshot) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO events(layer, peak_p95, peak_loss, snapshot) VALUES (?,?,?,?)",
                    new String[]{"id"}
            );
            ps.setString(1, layer);
            if (peakP95 != null) {
                ps.setDouble(2, peakP95);
            } else {
                ps.setNull(2, java.sql.Types.DOUBLE);
            }
            ps.setDouble(3, peakLoss);
            ps.setString(4, snapshot);
            return ps;
        }, kh);
        Number key = kh.getKey();
        return key != null ? key.longValue() : -1L;
    }

    public void updatePeaks(long id, Double peakP95, double peakLoss) {
        jdbc.update("""
                UPDATE events
                SET peak_p95 = CASE
                        WHEN ? IS NULL THEN peak_p95
                        WHEN peak_p95 IS NULL THEN ?
                        ELSE GREATEST(peak_p95, ?)
                    END,
                    peak_loss = GREATEST(peak_loss, ?)
                WHERE id = ?
                """, peakP95, peakP95, peakP95, peakLoss, id);
    }

    public void updateSnapshot(long id, String snapshot) {
        jdbc.update("UPDATE events SET snapshot = ? WHERE id = ?", snapshot, id);
    }

    public void closeEvent(long id) {
        jdbc.update("UPDATE events SET ended_at = now() WHERE id = ? AND ended_at IS NULL", id);
    }

    public List<EventRow> findOpenEvents() {
        return jdbc.query("""
                SELECT id, started_at, ended_at, layer, peak_p95, peak_loss, snapshot
                FROM events
                WHERE ended_at IS NULL
                ORDER BY started_at DESC
                """, (rs, i) -> mapRow(rs));
    }

    public List<Map<String, Object>> findRecent(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return jdbc.queryForList("""
                SELECT id, started_at, ended_at, layer, peak_p95, peak_loss, snapshot
                FROM events
                ORDER BY started_at DESC
                LIMIT ?
                """, safeLimit);
    }

    private static EventRow mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp start = rs.getTimestamp("started_at");
        Timestamp end = rs.getTimestamp("ended_at");
        return new EventRow(
                rs.getLong("id"),
                start != null ? start.toInstant() : null,
                end != null ? end.toInstant() : null,
                rs.getString("layer"),
                (Double) rs.getObject("peak_p95"),
                rs.getDouble("peak_loss"),
                rs.getString("snapshot")
        );
    }
}

