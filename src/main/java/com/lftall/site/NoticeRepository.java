package com.lftall.site;

import static com.lftall.common.db.Jdbc.instant;
import static com.lftall.common.db.Jdbc.ts;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 서비스 공지 (V6 notices + V17 send_pending) · 공지 알림 받는 사람. SQL 은 JdbcTemplate 로 직접.
 * status = DRAFT · SCHEDULED · PUBLISHED · ENDED, 상단 띠(pinned)는 게시 중인 것 중 하나만 (uq_notices_pinned).
 * sent_at = 알림을 큐에 넣은(예약이면 넣을) 시각 = 잠금, send_pending = 예약이라 아직 안 넣음
 */
@Repository
public class NoticeRepository {

	public record Row(UUID id, String kind, String title, String summary, String body, String infoJson,
			boolean pinned, Instant startAt, Instant endAt, NoticeStatus status, boolean mail, boolean dm, String audience,
			Instant sentAt, boolean sendPending, Instant publishedAt, Instant updatedAt) {
	}

	/** 관리자가 고치는 칸 */
	public record Fields(String kind, String title, String body, boolean pinned, Instant startAt, Instant endAt,
			boolean mail, boolean dm, String audience) {
	}

	private static final String COLUMNS = """
			id, kind, title, summary, body, info::text AS info, pinned, start_at, end_at, status, mail, dm, audience,
			sent_at, send_pending, published_at, updated_at""";

	/** 게시일 = 게시한 시각 (예약이었으면 시작 시각) */
	private static final String PUBLIC_ORDER = " ORDER BY pinned DESC, published_at DESC, id DESC";

	private final JdbcTemplate jdbc;

	public NoticeRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 관리자 ───────────

	/** 전체 (게시 중 · 예약 · 임시저장 · 종료), 최근 수정순 */
	public List<Row> all() {
		return jdbc.query("SELECT " + COLUMNS + " FROM notices ORDER BY updated_at DESC, id DESC",
				NoticeRepository::row);
	}

	public Optional<Row> lock(UUID id) {
		return jdbc.query("SELECT " + COLUMNS + " FROM notices WHERE id = ? FOR UPDATE", NoticeRepository::row, id)
				.stream().findFirst();
	}

	public UUID insert(Fields f) {
		return jdbc.queryForObject("""
				INSERT INTO notices (kind, title, body, pinned, start_at, end_at, mail, dm, audience)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
				RETURNING id""", UUID.class, f.kind(), f.title(), f.body(), f.pinned(), ts(f.startAt()), ts(f.endAt()),
				f.mail(), f.dm(), f.audience());
	}

	/** 내용 고치기 (상태 그대로 — 임시저장) */
	public void update(UUID id, Fields f) {
		jdbc.update("""
				UPDATE notices SET kind = ?, title = ?, body = ?, pinned = ?, start_at = ?, end_at = ?, mail = ?, dm = ?,
				                   audience = ?
				WHERE id = ?""", f.kind(), f.title(), f.body(), f.pinned(), ts(f.startAt()), ts(f.endAt()), f.mail(),
				f.dm(), f.audience(), id);
	}

	/** 게시 · 예약 (내용 + 상태 + 알림 잠금) */
	public void publish(UUID id, Fields f, NoticeStatus status, Instant publishedAt, Instant sentAt, boolean sendPending) {
		jdbc.update("""
				UPDATE notices SET kind = ?, title = ?, body = ?, pinned = ?, start_at = ?, end_at = ?, mail = ?, dm = ?,
				                   audience = ?, status = ?, published_at = ?, sent_at = ?, send_pending = ?
				WHERE id = ?""", f.kind(), f.title(), f.body(), f.pinned(), ts(f.startAt()), ts(f.endAt()), f.mail(),
				f.dm(), f.audience(), status.name(), ts(publishedAt), ts(sentAt), sendPending, id);
	}

	/** 상단 띠는 하나만 — 다른 게시 중 공지의 띠를 끔 (공지는 계속 게시) */
	public void unpinOthers(UUID id) {
		jdbc.update("UPDATE notices SET pinned = false WHERE pinned AND status = 'PUBLISHED' AND id <> ?", id);
	}

	/** 내리기 — 띠도 해제. 아직 안 보낸 예약 알림은 취소 (잠금도 풂) */
	public void end(UUID id) {
		jdbc.update("""
				UPDATE notices SET status = 'ENDED', pinned = false,
				                   sent_at = CASE WHEN send_pending THEN NULL ELSE sent_at END, send_pending = false
				WHERE id = ?""", id);
	}

	public void delete(UUID id) {
		jdbc.update("DELETE FROM notices WHERE id = ?", id);
	}

	/** 알림을 큐에 넣었음 */
	public void markSent(UUID id, String summary) {
		jdbc.update("UPDATE notices SET send_pending = false, sent_summary = ? WHERE id = ?", summary, id);
	}

	// ─────────── 예약 작업 ───────────

	/** 시작 시각이 된 예약 공지 (서버가 여러 대여도 한 대만 가져감) */
	public List<Row> dueToStart(Instant now) {
		return jdbc.query("SELECT " + COLUMNS + """
				 FROM notices WHERE status = 'SCHEDULED' AND start_at <= ?
				ORDER BY start_at, id FOR UPDATE SKIP LOCKED""", NoticeRepository::row, ts(now));
	}

	/** 예약 → 게시 (게시일 = 시작 시각) */
	public void start(UUID id) {
		jdbc.update("UPDATE notices SET status = 'PUBLISHED', published_at = start_at WHERE id = ?", id);
	}

	/** 끝 시각이 지난 게시 중 공지 → 종료 (띠도 해제). 바꾼 개수 */
	public int endExpired(Instant now) {
		return jdbc.update("""
				UPDATE notices SET status = 'ENDED', pinned = false
				WHERE status = 'PUBLISHED' AND end_at IS NOT NULL AND end_at <= ?""", ts(now));
	}

	// ─────────── 사용자 ───────────

	/** 게시 중 (kind 가 있으면 그 종류만) — 띠 공지 먼저, 최근 게시순 */
	public List<Row> published(String kind) {
		return kind == null
				? jdbc.query("SELECT " + COLUMNS + " FROM notices WHERE status = 'PUBLISHED'" + PUBLIC_ORDER,
						NoticeRepository::row)
				: jdbc.query("SELECT " + COLUMNS + " FROM notices WHERE status = 'PUBLISHED' AND kind = ?"
						+ PUBLIC_ORDER, NoticeRepository::row, kind);
	}

	public Optional<Row> published(UUID id) {
		return jdbc.query("SELECT " + COLUMNS + " FROM notices WHERE id = ? AND status = 'PUBLISHED'",
				NoticeRepository::row, id).stream().findFirst();
	}

	/** 새 글 수 — since(한국 날짜 3일 전 0시) 이후 게시 + 이 회원이 공지사항을 마지막으로 연 뒤 게시 (#124) */
	public int unread(UUID userId, Instant since) {
		Integer n = jdbc.queryForObject("""
				SELECT count(*) FROM notices
				WHERE status = 'PUBLISHED' AND COALESCE(published_at, updated_at) >= ?
				  AND COALESCE(published_at, updated_at) > COALESCE((SELECT notices_seen_at FROM users WHERE id = ?), '-infinity')""",
				Integer.class, ts(since), userId);
		return n == null ? 0 : n;
	}

	public void markSeen(UUID userId, Instant at) {
		jdbc.update("UPDATE users SET notices_seen_at = ? WHERE id = ?", ts(at), userId);
	}

	public Optional<Row> pinned() {
		return jdbc.query("SELECT " + COLUMNS + " FROM notices WHERE status = 'PUBLISHED' AND pinned",
				NoticeRepository::row).stream().findFirst();
	}

	// ─────────── 받는 사람 ───────────

	/** 공지 알림 받는 사람 — 대상 역할의 활동 중 회원 (정지 · 탈퇴 대기 · 관리자 제외). 이벤트면 수신 동의자만 */
	public List<UUID> recipients(String audience, boolean eventOnly) {
		return jdbc.queryForList("""
				SELECT id FROM users
				WHERE role = ANY (?::text[]) AND status = 'ACTIVE' AND (NOT ? OR marketing_opt_in)
				ORDER BY id""", UUID.class, (Object) roles(audience), eventOnly);
	}

	/**
	 * 받는 사람 수 — DeliveryService 와 같은 규칙: NOTICE 스위치 (기본 이메일 · DM 모두 끔, 8-6),
	 * DM 은 디스코드 연결한 사람만, 이메일은 이메일 스위치를 켠 사람만. ad = 이메일 받는 사람 중 이벤트 수신 동의
	 */
	public long[] reach(String audience) {
		return jdbc.queryForObject("""
				WITH t AS (
				    SELECT COALESCE(a.email, false) AS email, COALESCE(a.dm, false) AS dm,
				           d.user_id IS NOT NULL AS discord, u.marketing_opt_in AS ad
				    FROM users u
				    LEFT JOIN alert_prefs a ON a.user_id = u.id AND a.kind = 'NOTICE'
				    LEFT JOIN user_identities d ON d.user_id = u.id AND d.provider = 'DISCORD'
				    WHERE u.role = ANY (?::text[]) AND u.status = 'ACTIVE'
				)
				SELECT count(*) FILTER (WHERE email) AS mail,
				       count(*) FILTER (WHERE dm AND discord) AS dm,
				       count(*) FILTER (WHERE email AND ad) AS ad
				FROM t""", (rs, i) -> new long[] { rs.getLong("mail"), rs.getLong("dm"), rs.getLong("ad") },
				(Object) roles(audience));
	}

	private static String[] roles(String audience) {
		return switch (audience) {
			case "PLAYER" -> new String[] { "PLAYER" };
			case "ORG" -> new String[] { "ORG" };
			case "HOST" -> new String[] { "HOST" };
			default -> new String[] { "PLAYER", "ORG", "HOST" };
		};
	}

	private static Row row(ResultSet rs, int i) throws SQLException {
		return new Row(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("title"),
				rs.getString("summary"), rs.getString("body"), rs.getString("info"), rs.getBoolean("pinned"),
				instant(rs, "start_at"), instant(rs, "end_at"), NoticeStatus.valueOf(rs.getString("status")), rs.getBoolean("mail"),
				rs.getBoolean("dm"), rs.getString("audience"), instant(rs, "sent_at"), rs.getBoolean("send_pending"),
				instant(rs, "published_at"), instant(rs, "updated_at"));
	}

	// ─────────── 디스코드 채널 공지 (#217) ───────────

	/** 디스코드 채널에 아직 안 올린 게시된 공지 (하루 안), 오래된 것부터 limit 개 — NoticeAnnounceJob */
	public List<NoticeAnnounceJob.Row> announceDue(int limit) {
		return jdbc.query("""
				SELECT id, kind, title, body, audience, published_at FROM notices
				 WHERE discord_posted_at IS NULL AND status = 'PUBLISHED'
				   AND published_at > now() - interval '1 day'
				 ORDER BY published_at
				 LIMIT ?""", (rs, i) -> {
			Timestamp at = rs.getTimestamp("published_at");
			return new NoticeAnnounceJob.Row(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("title"),
					rs.getString("body"), rs.getString("audience"), at.toInstant());
		}, limit);
	}

	/** 디스코드 채널에 올렸다고 표시 */
	public void markAnnounced(UUID id) {
		jdbc.update("UPDATE notices SET discord_posted_at = now() WHERE id = ?", id);
	}

}
