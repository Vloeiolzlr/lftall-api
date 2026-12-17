package com.lftall.clan;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.clan.RecruitDtos.RecruitImage;
import com.lftall.common.ListSort;

/**
 * 클랜원 모집 글 = clan_recruits 표. 지운 글(deleted_at)은 어디서도 안 읽음.
 * status 는 "지금 모집 중인가" 로 읽음: 마감일 자정(closes_at)이 지났으면 DB 값이 OPEN 이어도 CLOSED (공고와 같음).
 * 게시 중(OPEN) 글은 클랜당 1개 — uq_clan_recruits_open (V10).
 * 사진은 images(jsonb, V28)에 JSON 문자열로. 옛 image_url · image_width · image_height 에는 첫 사진을 같이 씀 (옛 서버 · 안 쓰는 파일 정리용)
 */
@Repository
public class RecruitRepository {

	/**
	 * 모집 글 1개 (status 는 마감일을 반영한 값). sourceUrl · permissionNote 는 운영자가 대신 올린 글만 (#112)
	 */
	record RecruitRow(UUID id, UUID clanId, String title, List<String> extraGames, List<String> activities,
			List<String> conditions, String body, String imagesJson,
			RecruitStatus status, LocalDate closesOn, long views, boolean hidden, Instant postedAt, Instant createdAt,
			String sourceUrl, String permissionNote) {
	}

	/** 저장할 값 (서비스가 검사 · 정리한 뒤). first = 첫 사진 (없으면 null) — 옛 이미지 3칸에 씀 */
	record RecruitData(String title, List<String> extraGames, List<String> activities, List<String> conditions,
			String body, String imagesJson, RecruitImage first, RecruitStatus status, LocalDate closesOn, String closesTz,
			Instant closesAt) {
	}

	/**
	 * 목록 한 줄 — games 는 클랜 운영 중 팀 게임(코드, 만든 순서), servers 는 팀 서버(겹치면 한 번).
	 * managed = 운영자가 대신 만든 클랜의 글 (#112), logoUrl = 클랜 로고 (#118)
	 */
	record ListRow(UUID id, UUID clanId, String tag, String name, List<String> games, List<String> servers,
			List<String> extraGames, String title, List<String> activities, List<String> conditions,
			LocalDate closesOn, Instant postedAt, boolean managed, String logoUrl) {
	}

	/** 관리 탭 한 줄 */
	record MineRow(UUID id, String title, RecruitStatus status, LocalDate closesOn, int joinCount, long views, Instant at) {
	}

	/** 목록 필터 (null 이면 안 거름). game 은 코드 */
	record ListFilter(String game, String server, String act, String cond, String q) {
	}

	private static final String STATUS = """
			CASE WHEN r.status = 'OPEN' AND r.closes_at <= now() THEN 'CLOSED' ELSE r.status END""";

	private static final String LIVE = "r.status = 'OPEN' AND (r.closes_at IS NULL OR r.closes_at > now())";

	/** 목록에 보이는 게임 팀 — 운영 중 + 대신 만든 클랜 팀 (#112) */
	private static final String TEAM_LISTED = "t.status IN ('ACTIVE', 'MANAGED')";

	private final JdbcTemplate jdbc;

	public RecruitRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 읽기 ───────────

	public Optional<RecruitRow> find(UUID id) {
		return jdbc.query("SELECT r.*, " + STATUS + " AS live_status FROM clan_recruits r "
				+ "WHERE r.id = ? AND r.deleted_at IS NULL", this::row, id).stream().findFirst();
	}

	/** GET /api/recruits — 인증 클랜 · 대신 만든 클랜의 게시 중 · 안 숨긴 글. 기본 · LATEST = 최근 게시 순, POPULAR = 조회수순 */
	public List<ListRow> list(ListFilter f, ListSort sort) {
		var sql = new StringBuilder("""
				SELECT r.id, r.clan_id, c.tag::text AS tag, c.name, r.extra_games, r.title, r.activities, r.conditions,
				       r.closes_on, r.posted_at, c.managed, c.logo_url,
				       ARRAY(SELECT t.game FROM clan_teams t WHERE t.clan_id = c.id AND %s
				             ORDER BY t.created_at, t.id) AS games,
				       ARRAY(SELECT DISTINCT t.server FROM clan_teams t WHERE t.clan_id = c.id AND %s)
				             AS servers
				FROM clan_recruits r JOIN clans c ON c.id = r.clan_id
				WHERE c.status = 'APPROVED' AND r.hidden_at IS NULL AND r.deleted_at IS NULL AND
				""".formatted(TEAM_LISTED, TEAM_LISTED)).append(LIVE);
		var args = new ArrayList<Object>();
		if (f.game() != null) {
			sql.append(" AND EXISTS (SELECT 1 FROM clan_teams t WHERE t.clan_id = c.id AND " + TEAM_LISTED
					+ " AND t.game = ?)");
			args.add(f.game());
		}
		if (f.server() != null) {
			sql.append(" AND EXISTS (SELECT 1 FROM clan_teams t WHERE t.clan_id = c.id AND " + TEAM_LISTED
					+ " AND t.server = ?)");
			args.add(f.server());
		}
		if (f.act() != null) {
			sql.append(" AND r.activities @> ARRAY[?]::text[]");
			args.add(f.act());
		}
		if (f.cond() != null) {
			sql.append(" AND r.conditions @> ARRAY[?]::text[]");
			args.add(f.cond());
		}
		if (f.q() != null) {
			sql.append(" AND (r.title ILIKE ? OR c.name ILIKE ? OR c.tag::text ILIKE ?)");
			String like = "%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
			args.addAll(List.of(like, like, like));
		}
		sql.append(sort == ListSort.POPULAR ? " ORDER BY r.views DESC, r.posted_at DESC, r.id DESC"
				: " ORDER BY r.posted_at DESC, r.id DESC");
		return jdbc.query(sql.toString(),
				(rs, i) -> new ListRow(rs.getObject("id", UUID.class), rs.getObject("clan_id", UUID.class),
						rs.getString("tag"), rs.getString("name"), strings(rs, "games"), strings(rs, "servers"),
						strings(rs, "extra_games"), rs.getString("title"), strings(rs, "activities"),
						strings(rs, "conditions"), rs.getObject("closes_on", LocalDate.class), instant(rs, "posted_at"),
						rs.getBoolean("managed"), rs.getString("logo_url")),
				args.toArray());
	}

	/** GET /api/clans/{id}/recruits?status=ALL — 이 클랜 글 전부 (지운 글 빼고), 최근 만든 순 */
	public List<MineRow> mine(UUID clanId) {
		return jdbc.query("""
				SELECT r.id, r.title, %s AS live_status, r.closes_on, r.views,
				       (SELECT count(*) FROM requests q WHERE q.recruit_id = r.id AND q.status <> 'CANCELED') AS join_count,
				       CASE %s WHEN 'OPEN' THEN r.posted_at
				               WHEN 'CLOSED' THEN coalesce(r.closed_at, r.closes_at, r.updated_at)
				               ELSE r.updated_at END AS at
				FROM clan_recruits r
				WHERE r.clan_id = ? AND r.deleted_at IS NULL
				ORDER BY r.created_at DESC, r.id DESC""".formatted(STATUS, STATUS),
				(rs, i) -> new MineRow(rs.getObject("id", UUID.class), rs.getString("title"),
						RecruitStatus.valueOf(rs.getString("live_status")), rs.getObject("closes_on", LocalDate.class), rs.getInt("join_count"),
						rs.getLong("views"), instant(rs, "at")),
				clanId);
	}

	/** 받은 가입 신청 수 (취소한 것 빼고) */
	public int joinCount(UUID recruitId) {
		Integer n = jdbc.queryForObject(
				"SELECT count(*) FROM requests WHERE recruit_id = ? AND status <> 'CANCELED'", Integer.class,
				recruitId);
		return n == null ? 0 : n;
	}

	public int memberCount(UUID clanId) {
		Integer n = jdbc.queryForObject("SELECT count(*) FROM clan_members WHERE clan_id = ?", Integer.class,
				clanId);
		return n == null ? 0 : n;
	}

	/** 인증 클랜에서 내 가장 높은 역할 (LEADER > STAFF > MEMBER), 없으면 빈 값 */
	public Optional<String> highestRole(UUID userId) {
		return jdbc.queryForList("""
				SELECT m.role FROM clan_members m JOIN clans c ON c.id = m.clan_id
				WHERE m.user_id = ? AND c.status = 'APPROVED'
				ORDER BY array_position(ARRAY['LEADER', 'STAFF', 'MEMBER'], m.role) LIMIT 1""", String.class, userId)
			.stream().findFirst();
	}

	/** 이 모집 글로 보낸 내 가입 신청이 대기 중인지 (48시간 기한 안) */
	public boolean joinPending(UUID recruitId, UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM requests
				               WHERE recruit_id = ? AND from_user_id = ? AND status = 'PENDING' AND expires_at > now())""",
				Boolean.class, recruitId, userId));
	}

	public String userTimezone(UUID userId) {
		return jdbc.queryForObject("SELECT timezone FROM users WHERE id = ?", String.class, userId);
	}

	/** 직접 올린 공개 업로드인지 (홍보 이미지 = RECRUIT_IMAGE) */
	public boolean ownsUpload(UUID userId, String storageKey) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM uploads
				               WHERE owner_user_id = ? AND purpose = 'RECRUIT_IMAGE' AND storage_key = ? AND NOT is_private)""",
				Boolean.class, userId, storageKey));
	}

	// ─────────── 쓰기 ───────────

	/** 새 글. 게시(OPEN)면 posted_at = 지금. 게시 중 글이 이미 있으면 uq_clan_recruits_open (DuplicateKeyException) */
	public UUID insert(UUID clanId, UUID authorUserId, RecruitData d) {
		return jdbc.queryForObject("""
				INSERT INTO clan_recruits (clan_id, author_user_id, title, extra_games, activities, conditions, body,
				                           images, image_url, image_width, image_height, status, closes_on, closes_tz,
				                           closes_at, posted_at)
				VALUES (?, ?, ?, ?::text[], ?::text[], ?::text[], ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?,
				        CASE WHEN ? = 'OPEN' THEN now() END)
				RETURNING id""", UUID.class, clanId, authorUserId, d.title(), array(d.extraGames()),
				array(d.activities()), array(d.conditions()), d.body(), d.imagesJson(), url(d.first()),
				width(d.first()), height(d.first()), d.status().name(), d.closesOn(), d.closesTz(), timestamp(d.closesAt()), d.status().name());
	}

	/** 폼 값 바꾸기. 처음 게시하면 posted_at = 지금 (views · hidden 은 그대로) */
	public void update(UUID id, RecruitData d) {
		jdbc.update("""
				UPDATE clan_recruits SET title = ?, extra_games = ?::text[], activities = ?::text[],
				       conditions = ?::text[], body = ?, images = ?::jsonb, image_url = ?, image_width = ?,
				       image_height = ?, status = ?, closes_on = ?, closes_tz = ?, closes_at = ?,
				       posted_at = CASE WHEN ? = 'OPEN' THEN coalesce(posted_at, now()) ELSE posted_at END
				WHERE id = ?""", d.title(), array(d.extraGames()), array(d.activities()), array(d.conditions()),
				d.body(), d.imagesJson(), url(d.first()), width(d.first()), height(d.first()), d.status().name(), d.closesOn(), d.closesTz(),
				timestamp(d.closesAt()), d.status().name(), id);
	}

	/** 먼저 마감 */
	public void close(UUID id) {
		jdbc.update("UPDATE clan_recruits SET status = 'CLOSED', closed_at = now() WHERE id = ? AND status = 'OPEN'",
				id);
	}

	/** 삭제 = 숨김 (가입 신청 기록이 글을 가리키므로). 게시 중이었으면 마감도 */
	public void delete(UUID id) {
		jdbc.update("""
				UPDATE clan_recruits SET deleted_at = now(),
				       closed_at = CASE WHEN status = 'OPEN' THEN now() ELSE closed_at END,
				       status = CASE WHEN status = 'OPEN' THEN 'CLOSED' ELSE status END
				WHERE id = ?""", id);
	}

	/** 지운 글로 들어와 대기 중인 가입 신청 → CLOSED */
	public List<UUID> closePendingJoins(UUID recruitId) {
		return jdbc.queryForList("""
				UPDATE requests SET status = 'CLOSED', decided_at = now(), from_unread = true
				WHERE recruit_id = ? AND status = 'PENDING'
				RETURNING id""", UUID.class, recruitId);
	}

	/** 마감일 자정이 지난 게시 중 글 → CLOSED. clanId 가 있으면 그 클랜만 (새 글 게시 전 정리) */
	public int closeExpired(UUID clanId) {
		return jdbc.update("""
				UPDATE clan_recruits SET status = 'CLOSED', closed_at = closes_at
				WHERE status = 'OPEN' AND closes_at <= now() AND (?::uuid IS NULL OR clan_id = ?)""", clanId, clanId);
	}

	/** 대신 올린 글 칸 (#112) — 원문 링크 · 허락 메모 */
	public void setManagedExtra(UUID id, String sourceUrl, String permissionNote) {
		jdbc.update("UPDATE clan_recruits SET source_url = ?, permission_note = ? WHERE id = ?", sourceUrl,
				permissionNote, id);
	}

	public void incrementViews(UUID id) {
		jdbc.update("UPDATE clan_recruits SET views = views + 1 WHERE id = ?", id);
	}

	// ─────────── 안쪽 ───────────

	private RecruitRow row(ResultSet rs, int i) throws SQLException {
		return new RecruitRow(rs.getObject("id", UUID.class), rs.getObject("clan_id", UUID.class),
				rs.getString("title"), strings(rs, "extra_games"), strings(rs, "activities"),
				strings(rs, "conditions"), rs.getString("body"), rs.getString("images"), RecruitStatus.valueOf(rs.getString("live_status")), rs.getObject("closes_on", LocalDate.class), rs.getLong("views"),
				rs.getObject("hidden_at") != null, instant(rs, "posted_at"), instant(rs, "created_at"),
				rs.getString("source_url"), rs.getString("permission_note"));
	}

	private static List<String> strings(ResultSet rs, String column) throws SQLException {
		Array a = rs.getArray(column);
		return a == null ? List.of() : Arrays.asList((String[]) a.getArray());
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		var t = rs.getObject(column, OffsetDateTime.class);
		return t == null ? null : t.toInstant();
	}

	private static String[] array(List<String> values) {
		return values.toArray(String[]::new);
	}

	private static String url(RecruitImage i) {
		return i == null ? null : i.url();
	}

	private static Integer width(RecruitImage i) {
		return i == null ? null : i.width();
	}

	private static Integer height(RecruitImage i) {
		return i == null ? null : i.height();
	}

	private static OffsetDateTime timestamp(Instant at) {
		return at == null ? null : at.atOffset(java.time.ZoneOffset.UTC);
	}

}
