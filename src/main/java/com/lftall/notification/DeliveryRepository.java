package com.lftall.notification;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.auth.User.Role;

/**
 * notification_deliveries (V13) — DM · 이메일 발송 대기표 (SQL 직접)
 */
@Repository
public class DeliveryRepository {

	/** 받는 사람 — discordId 는 연결 안 했으면 null, email = 로그인 이메일 */
	public record Recipient(UUID userId, Role role, boolean active, String discordId, String email) {
	}

	/** 보낼 차례가 된 줄. attempts 는 이번 시도를 센 값 */
	public record Due(UUID id, UUID notificationId, Instant notificationAt, UUID userId, String channel,
			String emailTo, String note, String inviteServerId, String inviteFallback, int attempts) {
	}

	/** 알림 내용 (DM · 이메일 문구 = 사이트 알림과 같게) */
	/** locale = 받는 사람 언어 (#161) — 링크 /en · 버튼 · 안내 문구 */
	public record Content(String kind, String title, String body, String href, String cta, String locale) {
	}

	private final JdbcTemplate jdbc;

	public DeliveryRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public Map<UUID, Recipient> recipients(Collection<UUID> userIds) {
		var out = new HashMap<UUID, Recipient>();
		jdbc.query("""
				SELECT u.id, u.role, u.status = 'ACTIVE' AS active, d.provider_user_id AS discord_id, u.email::text AS email
				FROM users u LEFT JOIN user_identities d ON d.user_id = u.id AND d.provider = 'DISCORD'
				WHERE u.id = ANY (?::uuid[]) AND u.status <> 'DELETED'""", rs -> { // 개인정보를 지운 회원에겐 안 보냄 (6-9)
			UUID id = rs.getObject("id", UUID.class);
			out.put(id, new Recipient(id, Role.valueOf(rs.getString("role")), rs.getBoolean("active"), rs.getString("discord_id"),
					rs.getString("email")));
		}, (Object) userIds.stream().map(UUID::toString).toArray(String[]::new));
		return out;
	}

	/** 한 줄 쌓기 — 같은 알림 · 같은 채널이 이미 있으면 그대로 (DM 실패 대체 이메일이 겹치지 않게) */
	public void insert(UUID notificationId, Instant notificationAt, UUID userId, String channel, String emailTo,
			String note, String inviteServerId, String inviteFallback) {
		jdbc.update("""
				INSERT INTO notification_deliveries (notification_id, notification_at, user_id, channel, email_to, extra)
				VALUES (?, ?, ?, ?, ?, jsonb_strip_nulls(jsonb_build_object(
				        'note', ?::text, 'inviteServerId', ?::text, 'inviteFallback', ?::text)))
				ON CONFLICT (notification_id, channel) DO NOTHING""",
				notificationId, OffsetDateTime.ofInstant(notificationAt, java.time.ZoneOffset.UTC), userId, channel,
				emailTo, note, inviteServerId, inviteFallback);
	}

	/**
	 * 안 보낸 기록 한 줄 (관리자 알림 발송 기록) — reason = SWITCH_OFF · NO_DISCORD · INACTIVE · NO_EMAIL.
	 * emailTo = 이메일이었다면 보냈을 곳 (비면 회원 이메일). 같은 알림 · 같은 채널이 이미 있으면 그대로
	 */
	public void skip(UUID notificationId, Instant notificationAt, UUID userId, String channel, String emailTo,
			String reason) {
		jdbc.update("""
				INSERT INTO notification_deliveries (notification_id, notification_at, user_id, channel, email_to, status, reason)
				VALUES (?, ?, ?, ?, ?, 'SKIPPED', ?)
				ON CONFLICT (notification_id, channel) DO NOTHING""",
				notificationId, OffsetDateTime.ofInstant(notificationAt, java.time.ZoneOffset.UTC), userId, channel,
				emailTo, reason);
	}

	/**
	 * 보낼 차례인 줄을 limit 개 가져가면서 시도 횟수 +1, 다음 시도 시각을 미리 미룸 (1분 · 5분 · 30분).
	 * 서버가 보내다 죽어도 그 시각에 다시 시도됨. SKIP LOCKED 라 서버가 여러 대여도 한 줄은 한 대만 가져감
	 */
	public List<Due> claim(int limit) {
		return jdbc.query("""
				UPDATE notification_deliveries d
				SET attempts = d.attempts + 1,
				    next_at = now() + CASE d.attempts WHEN 0 THEN interval '1 minute'
				                                      WHEN 1 THEN interval '5 minutes'
				                                      ELSE interval '30 minutes' END
				WHERE d.id IN (SELECT id FROM notification_deliveries
				               WHERE status = 'PENDING' AND next_at <= now()
				               ORDER BY next_at LIMIT ? FOR UPDATE SKIP LOCKED)
				RETURNING d.id, d.notification_id, d.notification_at, d.user_id, d.channel, d.email_to,
				          d.extra ->> 'note' AS note, d.extra ->> 'inviteServerId' AS invite_server,
				          d.extra ->> 'inviteFallback' AS invite_fallback, d.attempts""",
				(rs, i) -> new Due(rs.getObject("id", UUID.class), rs.getObject("notification_id", UUID.class),
						rs.getObject("notification_at", OffsetDateTime.class).toInstant(),
						rs.getObject("user_id", UUID.class), rs.getString("channel"), rs.getString("email_to"),
						rs.getString("note"), rs.getString("invite_server"), rs.getString("invite_fallback"),
						rs.getInt("attempts")),
				limit);
	}

	public Optional<Content> content(UUID notificationId, Instant at) {
		return jdbc.query("""
				SELECT n.kind, n.title, n.body, n.href, n.cta, u.locale
				  FROM notifications n LEFT JOIN users u ON u.id = n.user_id
				 WHERE n.id = ? AND n.created_at = ?""",
				(rs, i) -> new Content(rs.getString("kind"), rs.getString("title"), rs.getString("body"), rs.getString("href"),
						rs.getString("cta"), rs.getString("locale")),
				notificationId, OffsetDateTime.ofInstant(at, java.time.ZoneOffset.UTC)).stream().findFirst();
	}

	/** 지금 연결된 디스코드 id (보낼 때 다시 봄 — 그사이 해제했을 수 있음) */
	public Optional<String> discordId(UUID userId) {
		return jdbc.queryForList("SELECT provider_user_id FROM user_identities WHERE user_id = ? AND provider = 'DISCORD'",
				String.class, userId).stream().findFirst();
	}

	/** 활동 중인 회원의 로그인 이메일 */
	public Optional<String> email(UUID userId) {
		return jdbc.queryForList("SELECT email::text FROM users WHERE id = ? AND status = 'ACTIVE'", String.class, userId)
				.stream().findFirst();
	}

	public void sent(UUID id) {
		jdbc.update("UPDATE notification_deliveries SET status = 'SENT', sent_at = now(), last_error = NULL WHERE id = ?",
				id);
	}

	/** FAILED (다시 안 함, error = 실패 원문) */
	public void fail(UUID id, String error) {
		jdbc.update("UPDATE notification_deliveries SET status = 'FAILED', last_error = left(?, 500) WHERE id = ?",
				error, id);
	}

	/** SKIPPED (보낼 때 보니 보낼 곳이 없음) — reason = NO_DISCORD · NO_EMAIL */
	public void skipped(UUID id, String reason) {
		jdbc.update("UPDATE notification_deliveries SET status = 'SKIPPED', reason = ?, last_error = NULL WHERE id = ?",
				reason, id);
	}

	/** 다음 시도로 넘김 (시각은 claim 때 이미 미뤄 둠) */
	public void retryLater(UUID id, String error) {
		jdbc.update("UPDATE notification_deliveries SET last_error = left(?, 500) WHERE id = ?", error, id);
	}

	/** 알림의 dm = true (DM · 이메일 중 하나라도 보냄) */
	public void markDm(UUID notificationId, Instant at) {
		jdbc.update("UPDATE notifications SET dm = true WHERE id = ? AND created_at = ? AND NOT dm", notificationId,
				OffsetDateTime.ofInstant(at, java.time.ZoneOffset.UTC));
	}

	/** 90일 지난 DM · 이메일 발송 기록 삭제 (PartitionJob, #217) */
	public int deleteOld() {
		return jdbc.update("DELETE FROM notification_deliveries WHERE created_at < now() - interval '90 days'");
	}

}
