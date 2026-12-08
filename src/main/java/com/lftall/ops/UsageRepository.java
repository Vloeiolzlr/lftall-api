package com.lftall.ops;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 바깥 서비스 사용량 (V47 external_usage · lightsail_transfer_daily) */
@Repository
public class UsageRepository {

	/** 마지막으로 가져온 값. data = JSON 글자 (한 번도 성공 못 했으면 null) */
	public record Snapshot(String source, String data, Instant fetchedAt, String error, Instant failedAt) {
	}

	/** 기간 전송량 합계 · 기록이 있는 첫 날 */
	public record Transfer(long inBytes, long outBytes, LocalDate firstDay) {
	}

	private final JdbcTemplate jdbc;

	public UsageRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public void saveOk(String source, String json) {
		jdbc.update("""
				INSERT INTO external_usage (source, data, fetched_at, error, failed_at) VALUES (?, ?::jsonb, now(), NULL, NULL)
				ON CONFLICT (source) DO UPDATE SET data = EXCLUDED.data, fetched_at = now(), error = NULL, failed_at = NULL""",
				source, json);
	}

	/** 실패: 예전 값은 그대로 두고 이유만 남김 */
	public void saveError(String source, String error) {
		jdbc.update("""
				INSERT INTO external_usage (source, error, failed_at) VALUES (?, ?, now())
				ON CONFLICT (source) DO UPDATE SET error = EXCLUDED.error, failed_at = now()""", source, error);
	}

	public Optional<Snapshot> find(String source) {
		return jdbc.query("SELECT source, data::text, fetched_at, error, failed_at FROM external_usage WHERE source = ?",
				(rs, i) -> new Snapshot(rs.getString(1), rs.getString(2), at(rs.getTimestamp(3)), rs.getString(4),
						at(rs.getTimestamp(5))),
				source).stream().findFirst();
	}

	public void saveTransfer(LocalDate day, long inBytes, long outBytes) {
		jdbc.update("""
				INSERT INTO lightsail_transfer_daily (day, in_bytes, out_bytes) VALUES (?, ?, ?)
				ON CONFLICT (day) DO UPDATE SET in_bytes = EXCLUDED.in_bytes, out_bytes = EXCLUDED.out_bytes, updated_at = now()""",
				Date.valueOf(day), inBytes, outBytes);
	}

	/** from 날짜부터 (UTC) 합계 */
	public Transfer transferSince(LocalDate from) {
		return jdbc.queryForObject("""
				SELECT coalesce(sum(in_bytes), 0), coalesce(sum(out_bytes), 0), min(day)
				  FROM lightsail_transfer_daily WHERE day >= ?""", (rs, i) -> {
			Date d = rs.getDate(3);
			return new Transfer(rs.getLong(1), rs.getLong(2), d == null ? null : d.toLocalDate());
		}, Date.valueOf(from));
	}

	public int purgeTransfer(LocalDate before) {
		return jdbc.update("DELETE FROM lightsail_transfer_daily WHERE day < ?", Date.valueOf(before));
	}

	private static Instant at(Timestamp t) {
		return t == null ? null : t.toInstant();
	}

}
