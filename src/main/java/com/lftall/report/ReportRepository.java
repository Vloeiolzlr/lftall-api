package com.lftall.report;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Region;
import com.lftall.report.ReportRules.Kind;

/**
 * 신고 (V6 report_cases · reports · member_sanctions, V15). SQL 은 JdbcTemplate 로 직접.
 * 대상 4종류(공고 · 프로필 · 구단 · 모집 글)는 표가 달라서 종류마다 SQL 이 따로 있음
 */
@Repository
public class ReportRepository {

	/**
	 * 신고 대상 한 건 (숨긴 것도 찾음). ownerUserId = 제재 받는 사람 (공고 · 구단 → 구단 계정, 프로필 → 선수,
	 * 모집 글 → 클랜장), clanId = 모집 글의 클랜. visible = 남에게 보이는지. label = 공고 제목 / "닉네임 · 게임" /
	 * 구단명 / 모집 글 제목, owner · ownerMeta = 관리자 화면 표시, tags · body = 신고 시점 사본 재료
	 * (공고 본문 = 블록의 제목 · 내용 · 항목 전부), since = 주인 가입(모집 글이면 클랜 창단), posts = 작성 공고(모집 글) 수.
	 * 운영자가 대신 만든 구단(#110) · 클랜(#112)은 ownerUserId = null, since = 구단 · 클랜을 만든 때
	 */
	public record Target(Kind kind, UUID id, UUID ownerUserId, UUID clanId, boolean visible, String label,
			String owner, String ownerMeta, List<String> tags, String body, Instant since, Long posts) {
	}

	/** 묶음 한 줄 */
	public record CaseRow(UUID id, Kind kind, UUID targetId, ReportStatus status, boolean urgent, String snapshotJson,
			List<String> flagged, Instant firstAt, String action, String suspendDays, Instant decidedAt,
			String deciderLevel, String deciderName, String decisionNote) {
	}

	/** 신고 한 건. by = 신고자 표시 이름 */
	public record Entry(UUID caseId, UUID reporterUserId, String by, String reason, String text, Instant at) {
	}

	/** 주인의 지난 제재 횟수 (이력 표 기준) */
	public record Sanctions(int warns, int suspends) {
	}

	private final JdbcTemplate jdbc;

	public ReportRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 대상 ───────────

	public Optional<Target> target(Kind kind, UUID id) {
		return switch (kind) {
			case POSTING -> jdbc.query("""
					SELECT o.owner_user_id, p.title,
					       (SELECT string_agg(concat_ws(E'\n', NULLIF(s->>'heading', ''), NULLIF(s->>'body', ''),
					                                    (SELECT string_agg(i, E'\n') FROM jsonb_array_elements_text(
					                                         COALESCE(s->'items', '[]')) i WHERE i <> '')), E'\n\n')
					          FROM jsonb_array_elements(p.sections) s) AS description, p.game, p.level, p.position, o.name, o.verified,
					       (p.hidden_at IS NULL AND o.hidden_at IS NULL) AS visible,
					       COALESCE(u.created_at, o.created_at) AS created_at, o.managed,
					       (SELECT count(*) FROM postings x WHERE x.org_id = o.id) AS posts
					  FROM postings p JOIN orgs o ON o.id = p.org_id LEFT JOIN users u ON u.id = o.owner_user_id
					 WHERE p.id = ?""", (rs, i) -> new Target(kind, id, uuid(rs, 1), null, rs.getBoolean("visible"),
					rs.getString("title"), rs.getString("name"),
					orgMeta(rs.getBoolean("verified"), rs.getBoolean("managed")),
					tags(game(rs.getString("game")), level(rs.getString("level")), rs.getString("position")),
					rs.getString("description"), instant(rs, "created_at"), rs.getLong("posts")), id)
					.stream().findFirst();
			case PROFILE -> jdbc.query("""
					SELECT p.user_id, p.nickname::text AS nickname, p.bio, p.game, p.position, p.level,
					       p.hidden_at IS NULL AS visible, COALESCE(u.created_at, p.created_at) AS created_at, p.managed
					  FROM player_profiles p LEFT JOIN users u ON u.id = p.user_id
					 WHERE p.id = ?""", (rs, i) -> {
				String game = game(rs.getString("game"));
				String nick = rs.getString("nickname");
				return new Target(kind, id, uuid(rs, 1), null, rs.getBoolean("visible"),
						game == null ? nick : nick + " · " + game, nick,
						rs.getBoolean("managed") ? "운영자 등록 · 미가입 선수" : "선수 회원",
						tags(game, rs.getString("position"), level(rs.getString("level"))), rs.getString("bio"),
						instant(rs, "created_at"), null);
			}, id).stream().findFirst();
			case ORG -> jdbc.query("""
					SELECT o.owner_user_id, o.name, o.intro, o.games, o.level, o.region, o.verified,
					       o.hidden_at IS NULL AS visible, COALESCE(u.created_at, o.created_at) AS created_at, o.managed,
					       (SELECT count(*) FROM postings x WHERE x.org_id = o.id) AS posts
					  FROM orgs o LEFT JOIN users u ON u.id = o.owner_user_id
					 WHERE o.id = ?""", (rs, i) -> {
				var tags = new ArrayList<String>();
				for (String g : (String[]) rs.getArray("games").getArray()) {
					tags.add(game(g));
				}
				tags.addAll(tags(level(rs.getString("level")), region(rs.getString("region"))));
				return new Target(kind, id, uuid(rs, 1), null, rs.getBoolean("visible"), rs.getString("name"),
						rs.getString("name"), orgMeta(rs.getBoolean("verified"), rs.getBoolean("managed")), tags,
						rs.getString("intro"),
						instant(rs, "created_at"), rs.getLong("posts"));
			}, id).stream().findFirst();
			case RECRUIT -> jdbc.query("""
					SELECT c.leader_user_id, c.id AS clan_id, r.title, r.body, c.tag::text AS tag, c.name,
					       lp.nickname::text AS leader, c.managed,
					       (c.status = 'APPROVED' AND r.hidden_at IS NULL AND r.deleted_at IS NULL AND r.status = 'OPEN'
					        AND (r.closes_at IS NULL OR r.closes_at > now())) AS visible, c.created_at,
					       ARRAY(SELECT t.game FROM clan_teams t WHERE t.clan_id = c.id
					                AND t.status IN ('ACTIVE', 'MANAGED') ORDER BY t.created_at, t.id) AS games,
					       (SELECT count(*) FROM clan_recruits x
					         WHERE x.clan_id = c.id AND x.status <> 'DRAFT' AND x.deleted_at IS NULL) AS posts
					  FROM clan_recruits r JOIN clans c ON c.id = r.clan_id
					  LEFT JOIN player_profiles lp ON lp.user_id = c.leader_user_id
					 WHERE r.id = ? AND r.status <> 'DRAFT'""", (rs, i) -> {
				var tags = new ArrayList<String>();
				for (String g : (String[]) rs.getArray("games").getArray()) {
					tags.add(game(g));
				}
				tags.add("클랜원 모집");
				String leader = rs.getString("leader");
				return new Target(kind, id, uuid(rs, 1), uuid(rs, 2), rs.getBoolean("visible"), rs.getString("title"),
						"[" + rs.getString("tag") + "] " + rs.getString("name"),
						rs.getBoolean("managed") ? "운영자 등록 · 미가입 클랜"
								: leader == null ? "클랜" : "클랜 · 클랜장 " + leader,
						tags, rs.getString("body"),
						instant(rs, "created_at"), rs.getLong("posts"));
			}, id).stream().findFirst();
		};
	}

	/** 내 클랜 모집 글인지 (클랜원이면 내 것으로 봄) */
	public boolean clanMember(UUID clanId, UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM clan_members WHERE clan_id = ? AND user_id = ?)", Boolean.class,
				clanId, userId));
	}

	// ─────────── 사용자 신고 ───────────

	/** 이 대상의 미처리 묶음에 내 신고가 있는지 */
	public boolean reportedOpen(Kind kind, UUID targetId, UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM reports r JOIN report_cases c ON c.id = r.case_id
				                WHERE c.status = 'OPEN' AND r.kind = ? AND r.target_id = ? AND r.reporter_user_id = ?)
				""", Boolean.class, kind.name(), targetId, userId));
	}

	/**
	 * 미처리 묶음을 잠그고 가져옴. 없으면 지금 사본으로 새로 만듦 (동시에 두 명이 만들어도 uq_report_cases_open 으로 하나만).
	 * 처리 중인 묶음과 겹치면 한 번 더
	 */
	public CaseRow openCase(Kind kind, UUID targetId, String snapshotJson, List<String> flagged) {
		for (int i = 0; i < 2; i++) {
			jdbc.update("""
					INSERT INTO report_cases (kind, target_id, snapshot, flagged, urgent)
					VALUES (?, ?, ?::jsonb, ?, ?)
					ON CONFLICT (kind, target_id) WHERE status = 'OPEN' DO NOTHING
					""", kind.name(), targetId, snapshotJson, flagged.toArray(String[]::new),
					ReportRules.urgent(0, flagged));
			Optional<CaseRow> c = jdbc.query(CASE_SELECT + """
					 WHERE c.kind = ? AND c.target_id = ? AND c.status = 'OPEN'
					 FOR UPDATE OF c""", this::caseRow, kind.name(), targetId).stream().findFirst();
			if (c.isPresent()) {
				return c.get();
			}
		}
		throw new IllegalStateException("report case not found");
	}

	/** 신고 한 건 넣기. 이 묶음에 이미 신고했으면 false */
	public boolean addReport(UUID caseId, Kind kind, UUID targetId, UUID userId, String reason, String text) {
		return jdbc.update("""
				INSERT INTO reports (case_id, kind, target_id, reporter_user_id, reason, text)
				VALUES (?, ?, ?, ?, ?, ?)
				ON CONFLICT (case_id, reporter_user_id) DO NOTHING
				""", caseId, kind.name(), targetId, userId, reason, text) == 1;
	}

	/** 신고자 수 + 자동 감지로 긴급 다시 계산 */
	public void refreshUrgent(UUID caseId, List<String> flagged) {
		Integer n = jdbc.queryForObject("SELECT count(*) FROM reports WHERE case_id = ?", Integer.class, caseId);
		jdbc.update("UPDATE report_cases SET urgent = ? WHERE id = ?", ReportRules.urgent(n, flagged), caseId);
	}

	// ─────────── 관리자 목록 ───────────

	private static final String CASE_SELECT = """
			SELECT c.id, c.kind, c.target_id, c.status, c.urgent, c.snapshot::text AS snapshot, c.flagged, c.first_at,
			       c.action, c.suspend_days, c.decided_at, a.level AS decider_level, a.name AS decider_name,
			       c.decision_note
			  FROM report_cases c
			  LEFT JOIN admin_accounts a ON a.id = c.decided_by
			""";

	/** 미처리 전부 + 처리 완료 최근 closedLimit 건. status 가 있으면 그것만 */
	public List<CaseRow> cases(ReportStatus status, int closedLimit) {
		var out = new ArrayList<CaseRow>();
		if (status == null || status == ReportStatus.OPEN) {
			out.addAll(jdbc.query(CASE_SELECT + """
					 WHERE c.status = 'OPEN'
					 ORDER BY c.urgent DESC, (SELECT count(*) FROM reports r WHERE r.case_id = c.id) DESC, c.first_at
					""", this::caseRow));
		}
		if (status == null || status == ReportStatus.CLOSED) {
			out.addAll(jdbc.query(CASE_SELECT + """
					 WHERE c.status = 'CLOSED'
					 ORDER BY c.decided_at DESC
					 LIMIT ?""", this::caseRow, closedLimit));
		}
		return out;
	}

	/** 여러 묶음의 신고 (오래된 순). 신고자 이름 = 선수 닉네임 · 구단명 · 가입 이름 순 */
	public List<Entry> entries(Collection<UUID> caseIds) {
		if (caseIds.isEmpty()) {
			return List.of();
		}
		return jdbc.query("""
				SELECT r.case_id, r.reporter_user_id, COALESCE(p.nickname::text, o.name, u.display_name) AS by_name,
				       r.reason, r.text, r.created_at
				  FROM reports r
				  JOIN users u ON u.id = r.reporter_user_id
				  LEFT JOIN player_profiles p ON p.user_id = u.id
				  LEFT JOIN orgs o ON o.owner_user_id = u.id
				 WHERE r.case_id = ANY (?)
				 ORDER BY r.created_at, r.id
				""", (rs, i) -> new Entry(uuid(rs, 1), uuid(rs, 2), rs.getString(3), rs.getString(4), rs.getString(5),
				instant(rs, "created_at")), (Object) caseIds.toArray(UUID[]::new));
	}

	public Sanctions sanctions(UUID userId) {
		return jdbc.queryForObject("""
				SELECT count(*) FILTER (WHERE type = 'WARN'), count(*) FILTER (WHERE type = 'SUSPEND')
				  FROM member_sanctions WHERE user_id = ?""", (rs, i) -> new Sanctions(rs.getInt(1), rs.getInt(2)),
				userId);
	}

	// ─────────── 처리 ───────────

	/** 묶음 잠그기 (두 관리자가 동시에 눌러도 한 번만) */
	public Optional<CaseRow> lock(UUID caseId) {
		return jdbc.query(CASE_SELECT + " WHERE c.id = ? FOR UPDATE OF c", this::caseRow, caseId).stream()
				.findFirst();
	}

	/** 가장 많이 나온 사유 (숨김 사유 · 처리 기록) */
	public String topReason(UUID caseId) {
		return jdbc.queryForObject("""
				SELECT reason FROM reports WHERE case_id = ?
				 GROUP BY reason ORDER BY count(*) DESC, min(created_at) LIMIT 1""", String.class, caseId);
	}

	public List<UUID> reporters(UUID caseId) {
		return jdbc.queryForList("SELECT reporter_user_id FROM reports WHERE case_id = ? ORDER BY created_at",
				UUID.class, caseId);
	}

	/** 대상 숨김. 이미 숨긴 거면 처음 숨긴 시각 그대로 */
	public void hide(Kind kind, UUID targetId, String reason) {
		String table = switch (kind) {
			case POSTING -> "postings";
			case PROFILE -> "player_profiles";
			case ORG -> "orgs";
			case RECRUIT -> "clan_recruits";
		};
		jdbc.update("UPDATE " + table + " SET hidden_at = COALESCE(hidden_at, now()), hidden_reason = ? WHERE id = ?",
				reason, targetId);
	}

	/** 경고 +1 → 새 경고 수 */
	public int warn(UUID userId) {
		return jdbc.queryForObject("UPDATE users SET warn_count = warn_count + 1 WHERE id = ? RETURNING warn_count",
				Integer.class, userId);
	}

	/**
	 * 정지. days = 3 · 7 · 30 · PERM. 이미 더 길게 정지 중이면 긴 쪽 그대로 → 실제 끝나는 시각 (영구면 null).
	 * 탈퇴 대기 회원은 상태를 안 바꿈
	 */
	public Instant suspend(UUID userId, String days) {
		boolean perm = "PERM".equals(days);
		Instant until = perm ? null : Instant.now().plusSeconds(Long.parseLong(days) * 86_400);
		return jdbc.query("""
				UPDATE users
				   SET status = 'SUSPENDED',
				       suspend_perm = suspend_perm OR ?,
				       suspended_until = GREATEST(CASE WHEN status = 'SUSPENDED' THEN suspended_until END, ?)
				 WHERE id = ? AND status <> 'WITHDRAWING'
				RETURNING suspend_perm, suspended_until""",
				(rs, i) -> rs.getBoolean(1) ? null : instant(rs, "suspended_until"), perm,
				until == null ? null : Timestamp.from(until), userId).stream().findFirst().orElse(until);
	}

	/** 제재 이력 한 줄. adminId = null 이면 자동 처리 */
	public void sanction(UUID userId, String type, String days, Instant until, String reason, String message,
			String memo, UUID adminId, UUID caseId) {
		jdbc.update("""
				INSERT INTO member_sanctions (user_id, type, days, until, reason, message, memo, admin_id, report_case_id)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""", userId, type, days, until == null ? null : Timestamp.from(until),
				reason, message, memo, adminId, caseId);
	}

	/** 묶음 닫기 */
	public void close(UUID caseId, String action, String suspendDays, String ownerMessage, UUID adminId,
			String note) {
		jdbc.update("""
				UPDATE report_cases
				   SET status = 'CLOSED', action = ?, suspend_days = ?, owner_message = ?, decided_by = ?,
				       decided_at = now(), decision_note = ?
				 WHERE id = ?""", action, suspendDays, ownerMessage, adminId, note, caseId);
	}

	// ─────────── 줄 읽기 ───────────

	private CaseRow caseRow(ResultSet rs, int i) throws SQLException {
		return new CaseRow(uuid(rs, 1), Kind.valueOf(rs.getString("kind")), rs.getObject("target_id", UUID.class),
				ReportStatus.valueOf(rs.getString("status")), rs.getBoolean("urgent"), rs.getString("snapshot"),
				Arrays.asList((String[]) rs.getArray("flagged").getArray()), instant(rs, "first_at"),
				rs.getString("action"), rs.getString("suspend_days"), instant(rs, "decided_at"),
				rs.getString("decider_level"), rs.getString("decider_name"), rs.getString("decision_note"));
	}

	private static UUID uuid(ResultSet rs, int col) throws SQLException {
		return rs.getObject(col, UUID.class);
	}

	private static Instant instant(ResultSet rs, String col) throws SQLException {
		Timestamp t = rs.getTimestamp(col);
		return t == null ? null : t.toInstant();
	}

	/** 대신 만든 구단(#110)은 회원이 아님 */
	private static String orgMeta(boolean verified, boolean managed) {
		return managed ? "운영자 등록 · 미가입 팀" : "구단 회원 · " + (verified ? "인증" : "미인증");
	}

	private static String game(String code) {
		return code == null ? null : Game.valueOf(code).label();
	}

	private static String region(String code) {
		return code == null ? null : Region.valueOf(code).label();
	}

	private static String level(String code) {
		return code == null ? null : "PRO".equals(code) ? "프로" : "아마추어";
	}

	/** null · 빈 값 뺌 */
	private static List<String> tags(String... values) {
		return Arrays.stream(values).filter(v -> v != null && !v.isBlank()).toList();
	}

}
