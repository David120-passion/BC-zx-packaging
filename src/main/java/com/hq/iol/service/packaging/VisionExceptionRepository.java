package com.hq.iol.service.packaging;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

@Repository
public class VisionExceptionRepository {

    private final JdbcTemplate jdbc;

    public VisionExceptionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void registerPending(String serialNo, long refreshedAtMillis, long deadlineAtMillis, int timeoutSeconds) {
        jdbc.update("INSERT INTO vision_pending(serial_no,refreshed_at,deadline_at,timeout_seconds) VALUES(?,?,?,?) "
                        + "ON CONFLICT(serial_no) DO UPDATE SET refreshed_at=excluded.refreshed_at,"
                        + "deadline_at=excluded.deadline_at,timeout_seconds=excluded.timeout_seconds",
                serialNo, refreshedAtMillis, deadlineAtMillis, timeoutSeconds);
    }

    public void removePending(String serialNo) {
        jdbc.update("DELETE FROM vision_pending WHERE serial_no=?", serialNo);
    }

    public List<PendingVision> findPending() {
        return jdbc.query("SELECT serial_no,refreshed_at,deadline_at,timeout_seconds FROM vision_pending "
                        + "ORDER BY refreshed_at,serial_no",
                (rs, rowNum) -> new PendingVision(rs.getString("serial_no"), rs.getLong("refreshed_at"),
                        rs.getLong("deadline_at"), rs.getInt("timeout_seconds")));
    }

    public void recordTimeout(String serialNo, long refreshedAtMillis, long timedOutAtMillis, int timeoutSeconds) {
        jdbc.update("INSERT INTO vision_exception(serial_no,refreshed_at,timed_out_at,timeout_seconds) "
                        + "VALUES(?,?,?,?) ON CONFLICT(serial_no) DO NOTHING",
                serialNo, localTime(refreshedAtMillis).toString(), localTime(timedOutAtMillis).toString(), timeoutSeconds);
        removePending(serialNo);
    }

    public List<VisionException> findAll() {
        return jdbc.query("SELECT id,serial_no,refreshed_at,timed_out_at,timeout_seconds "
                        + "FROM vision_exception ORDER BY timed_out_at DESC,id DESC",
                (rs, rowNum) -> new VisionException(rs.getLong("id"), rs.getString("serial_no"),
                        LocalDateTime.parse(rs.getString("refreshed_at")),
                        LocalDateTime.parse(rs.getString("timed_out_at")), rs.getInt("timeout_seconds")));
    }

    private static LocalDateTime localTime(long epochMillis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault());
    }
}
