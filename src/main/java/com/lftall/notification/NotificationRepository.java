package com.lftall.notification;

import static com.lftall.common.db.Jdbc.instant;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.auth.User.Role;
import com.lftall.common.Lang;
import com.lftall.notification.DeliveryService.Created;
import com.lftall.notification.NotificationService.Reader;
import com.lftall.notification.NotificationDtos.AlertPref;
import com.lftall.notification.NotificationDtos.AppNotification;

/**
 * notifications (월별 파티션) · alert_prefs 표 읽기 · 쓰기 (SQL 직접).
 * notifications 의 PK 는 (id, created_at) — id 로만 찾아도 파티션마다 PK 인덱스를 씀
 */
@Repository
public class NotificationRepository {

	/** 목록에 보이는 기간 — 파티션은 달 단위로 지워서 90일이 지난 줄이 잠깐 남아 있을 수 있음 */
	static final String KEEP = "90 days";

	/** 알림 한 건 (받는 사람마다 하나) */
	public record NewNotification(UUID userId, String kind, String title, String body, String href, String cta) {
	}

	/** 설정 화면용 회원 정보 */
	record AccountRow(Role role, String email, boolean hasPassword, boolean google, String zone,
			String orgName, String discordName, String discordHandle, Instant discordLinkedAt, String locale) {
	}

	private final JdbcTemplate jdbc;

	public NotificationRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 알림 ───────────

	/** 한 건씩 넣고 (id, created_at) 을 돌려줌 — DM · 이메일 발송 대기표가 씀 */
	public List<Created> insert(List<NewNotification> list) {
		return list.stream().map(n -> jdbc.queryForObject("""
				INSERT INTO notifications (user_id, kind, title, body, href, cta) VALUES (?, ?, ?, ?, ?, ?)
				RETURNING id, created_at""",
				(rs, i) -> new Created(rs.getObject("id", UUID.class), instant(rs, "created_at"), n.userId()),
				n.userId(), n.kind(), n.title(), n.body(), n.href(), n.cta())).toList();
	}

	/** 최신순 limit 개. cursor 가 있으면 그 알림보다 오래된 것만 (커서 = 마지막으로 받은 알림 id) */
	public List<AppNotification> page(UUID userId, UUID cursor, int limit) {
		return jdbc.query("""
				SELECT n.id, n.kind, n.created_at, n.title, n.body, n.href, n.cta, n.dm, n.read_at IS NULL AS unread
				FROM notifications n
				WHERE n.user_id = ? AND n.created_at > now() - ?::interval
				  AND (?::uuid IS NULL OR (n.created_at, n.id) <
				       (SELECT c.created_at, c.id FROM notifications c WHERE c.id = ? AND c.user_id = ?))
				ORDER BY n.created_at DESC, n.id DESC
				LIMIT ?""", this::item, userId, KEEP, cursor, cursor, userId, limit);
	}

	/** 이 회원의 알림인지 (90일 안) */
	public boolean exists(UUID userId, UUID id) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM notifications
				               WHERE id = ? AND user_id = ? AND created_at > now() - ?::interval)""",
				Boolean.class, id, userId, KEEP));
	}

	/** 읽음 — 이미 읽었거나 남의 것이면 0 */
	public int markRead(UUID userId, UUID id) {
		return jdbc.update("UPDATE notifications SET read_at = now() WHERE id = ? AND user_id = ? AND read_at IS NULL",
				id, userId);
	}

	/** 모두 읽음 (idx_notifications_unread) */
	public int markAllRead(UUID userId) {
		return jdbc.update("UPDATE notifications SET read_at = now() WHERE user_id = ? AND read_at IS NULL", userId);
	}

	/** 받는 사람들의 시간대 · 언어 (문구의 경기 시각은 각자 시간대로, 문구는 각자 언어로 — L-4 #161) */
	public Map<UUID, Reader> readers(Collection<UUID> userIds) {
		var out = new HashMap<UUID, Reader>();
		if (userIds.isEmpty()) {
			return out;
		}
		jdbc.query("SELECT id, timezone, locale FROM users WHERE id = ANY (?::uuid[])", rs -> {
			out.put(rs.getObject("id", UUID.class),
					new Reader(zone(rs.getString("timezone")), Lang.of(rs.getString("locale"))));
		}, (Object) userIds.stream().map(UUID::toString).toArray(String[]::new));
		return out;
	}

	// ─────────── 설정 ───────────

	public Optional<AccountRow> account(UUID userId) {
		return jdbc.query("""
				SELECT u.role, u.email::text AS email, u.password_hash IS NOT NULL AS has_password, u.timezone, u.locale,
				       EXISTS (SELECT 1 FROM user_identities g WHERE g.user_id = u.id AND g.provider = 'GOOGLE') AS google,
				       o.name AS org_name, d.display_name AS discord_name, d.handle AS discord_handle,
				       d.linked_at AS discord_linked_at
				FROM users u
				LEFT JOIN orgs o ON o.owner_user_id = u.id
				LEFT JOIN user_identities d ON d.user_id = u.id AND d.provider = 'DISCORD'
				WHERE u.id = ?""",
				(rs, i) -> new AccountRow(Role.valueOf(rs.getString("role")), rs.getString("email"), rs.getBoolean("has_password"),
						rs.getBoolean("google"), rs.getString("timezone"), rs.getString("org_name"),
						rs.getString("discord_name"), rs.getString("discord_handle"),
						instant(rs, "discord_linked_at"), rs.getString("locale")),
				userId).stream().findFirst();
	}

	/** 알림 · DM · 메일 언어 바꾸기 (#161) */
	public void saveLocale(UUID userId, String locale) {
		jdbc.update("UPDATE users SET locale = ? WHERE id = ?", locale, userId);
	}

	/** 저장된 스위치 (없는 종류는 기본값) */
	public Map<String, AlertPref> prefs(UUID userId) {
		var out = new HashMap<String, AlertPref>();
		jdbc.query("SELECT kind, email, dm FROM alert_prefs WHERE user_id = ?",
				rs -> {
					out.put(rs.getString("kind"), new AlertPref(rs.getBoolean("email"), rs.getBoolean("dm")));
				}, userId);
		return out;
	}

	/** 여러 회원의 저장한 스위치 — 회원 id → 종류 → 스위치 (관리자 회원 목록) */
	public Map<UUID, Map<String, AlertPref>> prefs(Collection<UUID> userIds) {
		var out = new HashMap<UUID, Map<String, AlertPref>>();
		if (userIds.isEmpty()) {
			return out;
		}
		jdbc.query("SELECT user_id, kind, email, dm FROM alert_prefs WHERE user_id = ANY (?)",
				rs -> {
					out.computeIfAbsent(rs.getObject("user_id", UUID.class), k -> new HashMap<>())
						.put(rs.getString("kind"), new AlertPref(rs.getBoolean("email"), rs.getBoolean("dm")));
				}, (Object) userIds.toArray(new UUID[0]));
		return out;
	}

	/** 스위치 하나 저장 — 줄이 없으면 기본값(def)으로 만들고 그 채널만 바꿈 */
	public void savePref(UUID userId, String kind, AlertPref def, String channel, boolean on) {
		boolean email = "email".equals(channel);
		jdbc.update("""
				INSERT INTO alert_prefs (user_id, kind, email, dm) VALUES (?, ?, ?, ?)
				ON CONFLICT (user_id, kind) DO UPDATE SET %s = EXCLUDED.%<s""".formatted(email ? "email" : "dm"),
				userId, kind, email ? on : def.email(), email ? def.dm() : on);
	}

	// ─────────── 안쪽 ───────────

	private AppNotification item(ResultSet rs, int i) throws SQLException {
		return new AppNotification(rs.getObject("id", UUID.class).toString(), rs.getString("kind"),
				instant(rs, "created_at"), rs.getString("title"), rs.getString("body"), rs.getString("href"),
				rs.getString("cta"), rs.getBoolean("dm"), rs.getBoolean("unread"));
	}

	static ZoneId zone(String name) {
		try {
			return ZoneId.of(name == null ? "Asia/Seoul" : name);
		}
		catch (RuntimeException e) {
			return ZoneId.of("Asia/Seoul");
		}
	}

	// ─────────── 월별 파티션 (PartitionJob, #217) ───────────

	/** 이번 달 + 다음 3달 알림 파티션이 없으면 만듦 (V1 ensure_monthly_partitions) → 만든 수 */
	public Integer ensurePartitions(String storage) {
		return jdbc.queryForObject("SELECT ensure_monthly_partitions('notifications', 3, ?)", Integer.class,
				storage);
	}

	/** 이번 달 + 다음 3달 처리 기록 파티션 (V6 ensure_audit_partitions) → 만든 수 */
	public Integer ensureAuditPartitions() {
		return jdbc.queryForObject("SELECT ensure_audit_partitions(3)", Integer.class);
	}

	/** 90일이 지난 달 알림 파티션을 통째로 지움 (V1 drop_old_partitions) → 지운 수 */
	public Integer dropOldPartitions() {
		return jdbc.queryForObject("SELECT drop_old_partitions('notifications', interval '90 days')",
				Integer.class);
	}

}
