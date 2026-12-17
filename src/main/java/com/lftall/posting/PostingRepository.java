package com.lftall.posting;

import static com.lftall.common.db.Jdbc.instant;
import static com.lftall.common.db.Jdbc.strings;
import static com.lftall.common.db.Jdbc.ts;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.common.ListSort;

/**
 * postings · orgs 표 읽기 · 쓰기 (SQL 직접). sections(jsonb)는 JSON 문자열로 주고받음.
 * 값은 DB 모양 그대로(게임 OW2 · 지역 KR) — 화면 표시값으로 바꾸는 건 PostingService.
 * status 는 "지금 모집 중인가" 로 읽음: 마감일 자정(closes_at)이 지났으면 DB 값이 OPEN 이어도 CLOSED.
 */
@Repository
public class PostingRepository {

	/** 공고 한 줄 + 구단 이름 · 로고 · 인증. 등록 · 수정할 때 채워서 insert() · update() 로 저장 */
	static class PostingData {
		UUID id;
		UUID orgId;
		UUID ownerUserId;
		PostingKind kind;
		String title;
		String game;
		String position;            // = positions 의 첫 번째
		List<String> positions;     // 모집 포지션 여러 개 (#121)
		String requiredTier;
		String employmentType;
		String employmentDetail;
		String level;
		String region;
		String description;
		String sectionsJson;
		String questionsJson;   // 지원서 질문 (#102)
		String status;          // 읽을 때: 지금 상태 (마감일 지남 → CLOSED)
		LocalDate deadline;
		String deadlineTz;
		Instant closesAt;
		String contactDiscord;
		String contactEmail;
		String externalApplyUrl;   // 대신 올린 공고 (#110) — "지원하러 가기" 주소
		String sourceUrl;          // 팀이 올린 원문
		String permissionNote;     // 허락받은 곳 · 날짜 (관리자만)
		boolean translateEn;       // 영어 번역 켬 (#199)
		long views;
		Instant hiddenAt;
		Instant createdAt;
		String orgName;
		String orgLogoUrl;
		boolean orgVerified;
		boolean orgManaged;        // 운영자가 대신 만든 구단
	}

	/** 구단 한 줄 (상세의 org · 공고 주인 확인) */
	record OrgData(UUID id, UUID ownerUserId, String name, List<String> games, String region, String logoUrl,
			boolean verified, String founded, Instant hiddenAt, boolean managed) {
	}

	/** GET /api/postings 필터 — null 이면 그 조건 없음 */
	record ListFilter(PostingKind kind, String level, String game, String position, String region, List<String> types,
			boolean includeClosed, String q) {
	}

	/** 맞는 공고(matches)를 찾을 선수 조건 */
	record MatchTarget(UUID userId, String game, String level, String region, List<String> roles, String position,
			String subPositions, String staffPosition, Instant hiddenAt) {
	}

	private static final String SELECT = """
			SELECT p.*, o.owner_user_id, o.name AS org_name, o.logo_url AS org_logo_url, o.verified AS org_verified,
			       o.managed AS org_managed,
			       CASE WHEN p.status = 'OPEN' AND (p.closes_at IS NULL OR p.closes_at > now())
			            THEN 'OPEN' ELSE 'CLOSED' END AS live_status
			FROM postings p JOIN orgs o ON o.id = p.org_id
			""";

	// 남에게 보이는 공고: 공고 · 구단 모두 숨김 아님
	private static final String VISIBLE = "p.hidden_at IS NULL AND o.hidden_at IS NULL";
	private static final String LIVE = "p.status = 'OPEN' AND (p.closes_at IS NULL OR p.closes_at > now())";

	private final JdbcTemplate jdbc;

	public PostingRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public Optional<PostingData> findById(UUID id) {
		return jdbc.query(SELECT + " WHERE p.id = ?", this::map, id).stream().findFirst();
	}

	public Optional<OrgData> findOrg(UUID orgId) {
		return jdbc.query("SELECT * FROM orgs WHERE id = ?", this::mapOrg, orgId).stream().findFirst();
	}

	public Optional<OrgData> findOrgByOwner(UUID userId) {
		return jdbc.query("SELECT * FROM orgs WHERE owner_user_id = ?", this::mapOrg, userId).stream().findFirst();
	}

	public UUID insert(PostingData p) {
		return jdbc.queryForObject("""
				INSERT INTO postings (org_id, kind, title, game, position, positions, required_tier, employment_type,
				                      employment_detail, level, region, description, sections, deadline, deadline_tz,
				                      closes_at, contact_discord, contact_email, questions, external_apply_url, source_url,
				                      permission_note)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)
				RETURNING id""", UUID.class,
				p.orgId, p.kind.name(), p.title, p.game, p.position, p.positions.toArray(String[]::new), p.requiredTier, p.employmentType,
				p.employmentDetail, p.level, p.region, p.description, p.sectionsJson, p.deadline, p.deadlineTz, ts(p.closesAt), p.contactDiscord,
				p.contactEmail, p.questionsJson, p.externalApplyUrl, p.sourceUrl, p.permissionNote);
	}

	/** 폼 값만 바꿈 (status · views · hidden 은 그대로). 대신 올린 공고 칸 3개는 읽은 값 그대로 다시 씀 */
	public void update(PostingData p) {
		jdbc.update("""
				UPDATE postings SET kind = ?, title = ?, game = ?, position = ?, positions = ?, required_tier = ?,
				       employment_type = ?, employment_detail = ?, level = ?, region = ?, description = ?, sections = ?::jsonb, deadline = ?, deadline_tz = ?,
				       closes_at = ?, contact_discord = ?, contact_email = ?, questions = ?::jsonb,
				       external_apply_url = ?, source_url = ?, permission_note = ?
				WHERE id = ?""",
				p.kind.name(), p.title, p.game, p.position, p.positions.toArray(String[]::new), p.requiredTier,
				p.employmentType, p.employmentDetail, p.level, p.region, p.description, p.sectionsJson, p.deadline,
				p.deadlineTz, ts(p.closesAt), p.contactDiscord, p.contactEmail, p.questionsJson, p.externalApplyUrl, p.sourceUrl,
				p.permissionNote, p.id);
	}

	/** 영어 번역 켜기 · 끄기 (#199) */
	public void setTranslateEn(UUID id, boolean on) {
		jdbc.update("UPDATE postings SET translate_en = ? WHERE id = ?", on, id);
	}

	/** 구단에 번역을 켠 공고가 있는지 (구단 소개도 번역할지, #199). 숨긴 공고는 뺌 */
	public boolean orgHasTranslated(UUID orgId) {
		Boolean v = jdbc.queryForObject(
				"SELECT exists (SELECT 1 FROM postings WHERE org_id = ? AND translate_en AND hidden_at IS NULL)",
				Boolean.class, orgId);
		return Boolean.TRUE.equals(v);
	}

	/** 지원 · 결과 알림 기록도 같이 지워짐 (FK ON DELETE CASCADE) */
	public void delete(UUID id) {
		jdbc.update("DELETE FROM postings WHERE id = ?", id);
	}

	public void close(UUID id) {
		jdbc.update("UPDATE postings SET status = 'CLOSED', closed_at = now() WHERE id = ? AND status = 'OPEN'", id);
	}

	/** 자동 마감 작업용: 마감일 자정이 지난 OPEN 공고를 CLOSED 로. 바꾼 개수 */
	public int closeExpired() {
		return jdbc.update("""
				UPDATE postings SET status = 'CLOSED', closed_at = closes_at
				WHERE status = 'OPEN' AND closes_at <= now()""");
	}

	/**
	 * 마감일이 지나서 닫힌 공고를 마감일을 미루거나 상시로 고치면 다시 모집 중으로 (#140).
	 * 자동 마감은 closed_at = 그때 closes_at 이라, 직접 마감(closed_at = 누른 시각)한 공고는 그대로 둠
	 */
	public void reopenIfExpiryClosed(UUID id, Instant oldClosesAt) {
		jdbc.update("""
				UPDATE postings SET status = 'OPEN', closed_at = NULL
				WHERE id = ? AND status = 'CLOSED' AND closed_at = ?
				  AND (closes_at IS NULL OR closes_at > now())""", id, ts(oldClosesAt));
	}

	public void reopen(UUID id) {
		jdbc.update("UPDATE postings SET status = 'OPEN', closed_at = NULL WHERE id = ?", id);
	}

	public void addView(UUID id) {
		jdbc.update("UPDATE postings SET views = views + 1 WHERE id = ?", id);
	}

	/**
	 * GET /api/postings — 어떤 정렬이든 모집 중 먼저. 그다음
	 * 기본 = 마감 임박순(상시모집은 뒤) · LATEST = 최근 등록순 · POPULAR = 조회수순, 같으면 최근 등록순
	 */
	public List<PostingData> search(ListFilter f, ListSort sort, int page, int size) {
		var args = new ArrayList<Object>();
		String where = where(f, args);
		args.add(size);
		args.add((long) page * size);
		String then = switch (sort) {
			case LATEST -> "p.created_at DESC, p.id";
			case POPULAR -> "p.views DESC, p.created_at DESC, p.id";
			case DEFAULT -> "p.deadline NULLS LAST, p.created_at DESC, p.id";
		};
		return jdbc.query(SELECT + " WHERE " + where
				+ " ORDER BY (CASE WHEN " + LIVE + " THEN 0 ELSE 1 END), " + then
				+ " LIMIT ? OFFSET ?", this::map, args.toArray());
	}

	public long count(ListFilter f) {
		var args = new ArrayList<Object>();
		String where = where(f, args);
		return jdbc.queryForObject("SELECT count(*) FROM postings p JOIN orgs o ON o.id = p.org_id WHERE " + where,
				Long.class, args.toArray());
	}

	/** 내 공고 전체 — 마감 · 숨김 포함, 최근 등록순 */
	public List<PostingData> findByOrg(UUID orgId) {
		return jdbc.query(SELECT + " WHERE p.org_id = ? ORDER BY p.created_at DESC", this::map, orgId);
	}

	/** 공고별 지원 집계 (취소 제외) — 내 공고 목록에 붙임 */
	record ApplicantStats(int count, boolean hasNew) {
	}

	/** 구단의 공고마다 지원 수 · since 이후 지원 여부를 쿼리 한 번으로. 지원이 없는 공고는 빠짐 */
	public Map<UUID, ApplicantStats> applicantStats(UUID orgId, Instant since) {
		Map<UUID, ApplicantStats> out = new HashMap<>();
		jdbc.query("""
				SELECT a.posting_id, count(*) AS n, bool_or(a.applied_at >= ?) AS fresh
				FROM applications a JOIN postings p ON p.id = a.posting_id
				WHERE p.org_id = ? AND a.canceled_at IS NULL
				GROUP BY a.posting_id""",
				rs -> {
					out.put(rs.getObject("posting_id", UUID.class),
							new ApplicantStats(rs.getInt("n"), rs.getBoolean("fresh")));
				}, Timestamp.from(since), orgId);
		return out;
	}

	/** 같은 구단의 다른 공고 (상세 아래) — 모집 중 먼저, 최근 등록순 */
	public List<PostingData> others(UUID orgId, UUID exceptId, int limit) {
		return jdbc.query(SELECT + " WHERE p.org_id = ? AND p.id <> ? AND p.hidden_at IS NULL"
				+ " ORDER BY (CASE WHEN " + LIVE + " THEN 0 ELSE 1 END), p.created_at DESC LIMIT ?",
				this::map, orgId, exceptId, limit);
	}

	/** 선수 프로필 id 로 matches 조건 읽기 */
	public Optional<MatchTarget> findMatchTarget(UUID playerId) {
		return jdbc.query("SELECT * FROM player_profiles WHERE id = ?", this::mapTarget, playerId).stream().findFirst();
	}

	public Optional<MatchTarget> findMatchTargetByUser(UUID userId) {
		return jdbc.query("SELECT * FROM player_profiles WHERE user_id = ?", this::mapTarget, userId).stream()
				.findFirst();
	}

	/**
	 * 모집 중 · 숨김 아님 · 게임 · 레벨 · 지역이 같고, 선수면 주 포지션 · 가능 포지션(#128) 중 하나가,
	 * 스태프면 직무가 공고 포지션 중 하나인 공고
	 */
	public List<PostingData> matches(MatchTarget t, int limit) {
		var kinds = new ArrayList<String>();
		var args = new ArrayList<Object>(List.of(t.game(), t.level(), t.region()));
		if (t.roles().contains("PLAYER") && t.position() != null) {
			var mine = new ArrayList<String>(List.of(t.position()));
			if (t.subPositions() != null) {
				for (String s : t.subPositions().split(" · ")) {
					mine.add(s);
				}
			}
			kinds.add("(p.kind = 'PLAYER' AND p.positions && string_to_array(?, E'\\n'))");
			args.add(String.join("\n", mine));
		}
		if (t.roles().contains("STAFF") && t.staffPosition() != null) {
			kinds.add("(p.kind = 'STAFF' AND ? = ANY (p.positions))");
			args.add(t.staffPosition());
		}
		if (kinds.isEmpty()) {
			return List.of();
		}
		args.add(limit);
		return jdbc.query(SELECT + " WHERE " + VISIBLE + " AND " + LIVE
				+ " AND p.game = ? AND p.level = ? AND p.region = ? AND (" + String.join(" OR ", kinds) + ")"
				+ " ORDER BY p.deadline NULLS LAST, p.created_at DESC LIMIT ?", this::map, args.toArray());
	}

	/** 마감일의 기준 시간대 = 올린 사람 시간대 (BACKEND.md 10장) */
	public String userTimezone(UUID userId) {
		return jdbc.queryForObject("SELECT timezone FROM users WHERE id = ?", String.class, userId);
	}

	public boolean ownsUpload(UUID userId, String purpose, String storageKey) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM uploads
				               WHERE owner_user_id = ? AND purpose = ? AND storage_key = ? AND NOT is_private)""",
				Boolean.class, userId, purpose, storageKey));
	}

	// ─────────── 안쪽 ───────────

	private static String where(ListFilter f, List<Object> args) {
		var sql = new StringBuilder(VISIBLE);
		if (!f.includeClosed()) sql.append(" AND ").append(LIVE);
		if (f.kind() != null) add(sql, args, " AND p.kind = ?", f.kind().name());
		if (f.level() != null) add(sql, args, " AND p.level = ?", f.level());
		if (f.game() != null) add(sql, args, " AND p.game = ?", f.game());
		if (f.position() != null) add(sql, args, " AND p.positions @> ARRAY[?]::text[]", f.position());
		if (f.region() != null) add(sql, args, " AND p.region = ?", f.region());
		if (!f.types().isEmpty()) {
			sql.append(" AND p.employment_type IN (").append(String.join(", ", f.types().stream().map(t -> "?").toList()))
					.append(")");
			args.addAll(f.types());
		}
		if (f.q() != null) {
			// 제목 + 구단명. % _ 는 글자 그대로
			String like = "%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
			sql.append(" AND (p.title ILIKE ? OR o.name ILIKE ?)");
			args.add(like);
			args.add(like);
		}
		return sql.toString();
	}

	private static void add(StringBuilder sql, List<Object> args, String clause, Object value) {
		sql.append(clause);
		args.add(value);
	}

	private PostingData map(ResultSet rs, int i) throws SQLException {
		PostingData p = new PostingData();
		p.id = rs.getObject("id", UUID.class);
		p.orgId = rs.getObject("org_id", UUID.class);
		p.ownerUserId = rs.getObject("owner_user_id", UUID.class);
		p.kind = PostingKind.valueOf(rs.getString("kind"));
		p.title = rs.getString("title");
		p.game = rs.getString("game");
		p.position = rs.getString("position");
		p.positions = strings(rs, "positions");
		p.requiredTier = rs.getString("required_tier");
		p.employmentType = rs.getString("employment_type");
		p.employmentDetail = rs.getString("employment_detail");
		p.level = rs.getString("level");
		p.region = rs.getString("region");
		p.description = rs.getString("description");
		p.sectionsJson = rs.getString("sections");
		p.questionsJson = rs.getString("questions");
		p.status = rs.getString("live_status");
		p.deadline = rs.getObject("deadline", LocalDate.class);
		p.deadlineTz = rs.getString("deadline_tz");
		p.closesAt = instant(rs, "closes_at");
		p.contactDiscord = rs.getString("contact_discord");
		p.contactEmail = rs.getString("contact_email");
		p.externalApplyUrl = rs.getString("external_apply_url");
		p.sourceUrl = rs.getString("source_url");
		p.permissionNote = rs.getString("permission_note");
		p.translateEn = rs.getBoolean("translate_en");
		p.views = rs.getLong("views");
		p.hiddenAt = instant(rs, "hidden_at");
		p.createdAt = instant(rs, "created_at");
		p.orgName = rs.getString("org_name");
		p.orgLogoUrl = rs.getString("org_logo_url");
		p.orgVerified = rs.getBoolean("org_verified");
		p.orgManaged = rs.getBoolean("org_managed");
		return p;
	}

	private OrgData mapOrg(ResultSet rs, int i) throws SQLException {
		return new OrgData(rs.getObject("id", UUID.class), rs.getObject("owner_user_id", UUID.class),
				rs.getString("name"), strings(rs, "games"), rs.getString("region"), rs.getString("logo_url"),
				rs.getBoolean("verified"), rs.getString("founded"), instant(rs, "hidden_at"), rs.getBoolean("managed"));
	}

	private MatchTarget mapTarget(ResultSet rs, int i) throws SQLException {
		return new MatchTarget(rs.getObject("user_id", UUID.class), rs.getString("game"), rs.getString("level"),
				rs.getString("region"), strings(rs, "roles"), rs.getString("position"),
				rs.getString("sub_positions"), rs.getString("staff_position"), instant(rs, "hidden_at"));
	}

	// ─────────── 디스코드 채널 공지 (#217) ───────────

	/** 디스코드 채널에 아직 안 올린 새 공고 (하루 안), 오래된 것부터 limit 개 — PostingAnnounceJob */
	public List<PostingAnnounceJob.Row> announceDue(int limit) {
		return jdbc.query("""
				SELECT p.id, p.title, o.name AS org, o.verified, o.managed, p.kind, p.game,
				       array_to_string(p.positions, ' · ') AS position, p.required_tier, p.employment_type, p.level, p.region, p.deadline, p.created_at
				  FROM postings p JOIN orgs o ON o.id = p.org_id
				 WHERE p.discord_posted_at IS NULL AND p.status = 'OPEN' AND p.hidden_at IS NULL
				   AND p.created_at > now() - interval '1 day'
				 ORDER BY p.created_at
				 LIMIT ?""", (rs, i) -> {
			Date d = rs.getDate("deadline");
			Timestamp at = rs.getTimestamp("created_at");
			return new PostingAnnounceJob.Row(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("org"),
					rs.getBoolean("verified"), rs.getBoolean("managed"), PostingKind.valueOf(rs.getString("kind")), rs.getString("game"),
					rs.getString("position"), rs.getString("required_tier"), rs.getString("employment_type"),
					rs.getString("level"), rs.getString("region"), d == null ? null : d.toLocalDate(), at.toInstant());
		}, limit);
	}

	/** 디스코드 채널에 올렸다고 표시 */
	public void markAnnounced(UUID id) {
		jdbc.update("UPDATE postings SET discord_posted_at = now() WHERE id = ?", id);
	}

}
