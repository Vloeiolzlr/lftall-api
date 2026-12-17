package com.lftall.org;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.common.ReviewStatus;

/**
 * orgs · org_verifications · org_verification_docs 표 읽기 · 쓰기 (SQL 직접).
 * 값은 DB 모양 그대로(게임 OW2 · 지역 KR) — 화면 표시값으로 바꾸는 건 OrgService.
 * sections · links (jsonb) 는 JSON 문자열로 주고받음.
 */
@Repository
public class OrgRepository {

	/** 한 줄. 저장할 때 바꿔서 update() 로 넘기려고 필드를 열어 둠 */
	static class OrgData {
		UUID id;
		UUID ownerUserId;
		String name;
		List<String> games;
		String level;
		String region;
		String founded;
		String league;
		int rosterSize;
		int staffSize;
		String intro;
		String discord;
		String email;
		String logoUrl;
		String sectionsJson;
		String linksJson;
		boolean verified;
		boolean managed;   // 운영자가 대신 만든 구단 (주인 없음, #110)
		Instant hiddenAt;
		String hiddenReason;
	}

	/** 목록 거르기 (null = 안 거름). q 는 구단명 일부 */
	record ListFilter(String game, String level, String q) {
	}

	/** 목록 한 줄 = 구단 + 지금 모집 중인 공고 수 */
	record Listed(OrgData org, int openPostings) {
	}

	/** 가장 최근 인증 신청 (재제출 판단용) */
	record LastVerification(UUID id, ReviewStatus status, Boolean allowResubmit) {
	}

	private final JdbcTemplate jdbc;

	public OrgRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public Optional<OrgData> findById(UUID id) {
		return jdbc.query("SELECT * FROM orgs WHERE id = ?", this::map, id).stream().findFirst();
	}

	public Optional<OrgData> findByOwner(UUID userId) {
		return jdbc.query("SELECT * FROM orgs WHERE owner_user_id = ?", this::map, userId).stream().findFirst();
	}

	/**
	 * 구단 목록 (GET /api/orgs). 숨긴 구단 · 아직 등록 안 한 구단(region 없음)은 뺌.
	 * 정렬 = 모집 중인 공고 많은 순 → 최근 가입순. 모집 중 = 숨기지 않은 OPEN 공고 중 마감 시각 전
	 */
	public List<Listed> search(ListFilter f, int page, int size) {
		var args = new ArrayList<Object>();
		String where = where(f, args);
		args.add(size);
		args.add((long) page * size);
		return jdbc.query("""
				SELECT o.*, (SELECT count(*) FROM postings p
				             WHERE p.org_id = o.id AND p.hidden_at IS NULL AND p.status = 'OPEN'
				               AND (p.closes_at IS NULL OR p.closes_at > now())) AS open_postings
				FROM orgs o""" // 텍스트 블록은 줄 끝 공백을 지우므로 WHERE 앞뒤 공백은 따로
				+ " WHERE " + where + " ORDER BY open_postings DESC, o.created_at DESC, o.id DESC LIMIT ? OFFSET ?",
				(rs, i) -> new Listed(map(rs, i), rs.getInt("open_postings")), args.toArray());
	}

	public long count(ListFilter f) {
		var args = new ArrayList<Object>();
		return jdbc.queryForObject("SELECT count(*) FROM orgs o WHERE " + where(f, args), Long.class, args.toArray());
	}

	private static String where(ListFilter f, List<Object> args) {
		var sql = new StringBuilder("o.hidden_at IS NULL AND o.region IS NOT NULL");
		if (f.game() != null) {
			sql.append(" AND ? = ANY (o.games)");
			args.add(f.game());
		}
		if (f.level() != null) {
			sql.append(" AND o.level = ?");
			args.add(f.level());
		}
		if (f.q() != null) {
			// % _ 는 글자 그대로
			sql.append(" AND o.name ILIKE ?");
			args.add("%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
		}
		return sql.toString();
	}

	/** 대신 만든 구단 전부 (#110 관리자 목록) — 최근 만든 순 */
	public List<OrgData> findManaged() {
		return jdbc.query("SELECT * FROM orgs WHERE managed ORDER BY created_at DESC, id DESC", this::map);
	}

	/** 대신 만든 구단 빈 줄 (#110) — 이어서 update() 로 폼 값을 채움 */
	public UUID insertManaged(String name) {
		return jdbc.queryForObject("INSERT INTO orgs (name, managed) VALUES (?, true) RETURNING id", UUID.class, name);
	}

	/** 관리자 숨김 (#193) — 구단이 숨으면 공고 목록 · 상세 · 지원도 같이 막힘 (o.hidden_at 조건). 바뀐 줄 수 */
	public int hide(UUID id, String reason) {
		return jdbc.update("UPDATE orgs SET hidden_at = now(), hidden_reason = ? WHERE id = ? AND hidden_at IS NULL",
				reason, id);
	}

	/** 다시 보이기 (#193). 신고로 숨긴 것도 같이 풀림. 바뀐 줄 수 */
	public int unhide(UUID id) {
		return jdbc.update("UPDATE orgs SET hidden_at = NULL, hidden_reason = NULL WHERE id = ? AND hidden_at IS NOT NULL",
				id);
	}

	/** 폼 저장. 헤더 이름(users.display_name)도 구단명으로 맞춤 (대신 만든 구단은 주인이 없어서 안 함) */
	public void update(OrgData o) {
		jdbc.update("""
				UPDATE orgs SET
				    name = ?, games = string_to_array(?, ','), level = ?, region = ?, founded = ?, league = ?,
				    intro = ?, discord = ?, email = ?, logo_url = ?, links = ?::jsonb
				WHERE id = ?""",
				o.name, String.join(",", o.games), o.level, o.region, o.founded, o.league,
				o.intro, o.discord, o.email, o.logoUrl, o.linksJson, o.id);
		if (o.ownerUserId != null) {
			jdbc.update("UPDATE users SET display_name = ? WHERE id = ? AND display_name <> ?", o.name,
					o.ownerUserId, o.name);
		}
	}

	/** 이 회원이 이 용도로 올린 파일인지 (공개 파일은 storage_key, 비공개 파일은 id 로 찾음) */
	public boolean ownsPublicUpload(UUID userId, String purpose, String storageKey) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM uploads
				               WHERE owner_user_id = ? AND purpose = ? AND storage_key = ? AND NOT is_private)""",
				Boolean.class, userId, purpose, storageKey));
	}

	public boolean ownsPrivateUpload(UUID userId, String purpose, UUID uploadId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM uploads
				               WHERE owner_user_id = ? AND purpose = ? AND id = ? AND is_private)""",
				Boolean.class, userId, purpose, uploadId));
	}

	public Optional<LastVerification> lastVerification(UUID orgId) {
		return jdbc.query("""
				SELECT id, status, allow_resubmit FROM org_verifications
				WHERE org_id = ? ORDER BY submitted_at DESC, id DESC LIMIT 1""",
				(rs, i) -> new LastVerification(rs.getObject("id", UUID.class), ReviewStatus.valueOf(rs.getString("status")),
						(Boolean) rs.getObject("allow_resubmit")),
				orgId).stream().findFirst();
	}

	/** 인증 신청 + 서류 1장. 대기 중 신청이 이미 있으면 uq_org_verifications_pending 에 걸림 (DuplicateKeyException) */
	public UUID insertVerification(UUID orgId, String route, String applicantEmail, String factsJson, boolean resubmit,
			UUID uploadId, String docType) {
		UUID id = jdbc.queryForObject("""
				INSERT INTO org_verifications (org_id, route, applicant_email, facts, resubmit)
				VALUES (?, ?, ?, ?::jsonb, ?)
				RETURNING id""", UUID.class, orgId, route, applicantEmail, factsJson, resubmit);
		jdbc.update("INSERT INTO org_verification_docs (verification_id, upload_id, doc_type) VALUES (?, ?, ?)", id,
				uploadId, docType);
		return id;
	}

	public String userEmail(UUID userId) {
		return jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId);
	}

	private OrgData map(ResultSet rs, int i) throws SQLException {
		OrgData o = new OrgData();
		o.id = rs.getObject("id", UUID.class);
		o.ownerUserId = rs.getObject("owner_user_id", UUID.class);
		o.name = rs.getString("name");
		o.games = new ArrayList<>(Arrays.asList((String[]) rs.getArray("games").getArray()));
		o.level = rs.getString("level");
		o.region = rs.getString("region");
		o.founded = rs.getString("founded");
		o.league = rs.getString("league");
		o.rosterSize = rs.getInt("roster_size");
		o.staffSize = rs.getInt("staff_size");
		o.intro = rs.getString("intro");
		o.discord = rs.getString("discord");
		o.email = rs.getString("email");
		o.logoUrl = rs.getString("logo_url");
		o.sectionsJson = rs.getString("sections");
		o.linksJson = rs.getString("links");
		o.verified = rs.getBoolean("verified");
		o.managed = rs.getBoolean("managed");
		var hidden = rs.getObject("hidden_at", OffsetDateTime.class);
		o.hiddenAt = hidden == null ? null : hidden.toInstant();
		o.hiddenReason = rs.getString("hidden_reason");
		return o;
	}

}
