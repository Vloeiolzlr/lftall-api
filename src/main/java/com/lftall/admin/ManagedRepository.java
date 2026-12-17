package com.lftall.admin;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.auth.User;
import com.lftall.clan.ClanStatus;
import com.lftall.clan.RecruitStatus;
import com.lftall.posting.PostingStatus;

/**
 * 미가입 팀 공고 대신 올리기 (#110) — 대신 만든 구단(orgs.managed)의 공고 목록 · 넘겨주기. SQL 은 JdbcTemplate 로 직접.
 * 구단 · 공고 폼 저장은 OrgService · PostingService 가 함 (같은 검사).
 * 미가입 클랜 모집 글 대신 올리기 (#112) — 대신 만든 클랜(clans.managed)의 모집 글 목록 · 넘겨주기.
 * 클랜 · 모집 글 폼 저장은 ClanService · RecruitService
 */
@Repository
public class ManagedRepository {

	/** 대신 올린 공고 한 줄. status = 지금 상태 (마감일 지남 → CLOSED), hidden 은 따로 */
	public record PostingRow(UUID orgId, UUID id, String title, PostingStatus status, boolean hidden,
			String externalApplyUrl, String sourceUrl, String permissionNote, Instant createdAt) {
	}

	/** 잠근 대신 만든 구단 */
	public record ManagedOrgRef(UUID id, String name) {
	}

	/** 넘겨받을 구단 계정 + 그 구단. registered = 구단 정보를 등록함 (지역이 있음) */
	public record OrgAccount(UUID userId, String role, User.Status status, UUID orgId, String orgName,
			boolean registered, String discord, String email) {
	}

	/** 대신 올린 모집 글 한 줄. status = 지금 상태 (마감일 지남 → CLOSED), hidden 은 따로 */
	public record RecruitRow(UUID clanId, UUID id, String title, RecruitStatus status, boolean hidden, LocalDate closesOn,
			String sourceUrl, String permissionNote, Instant createdAt) {
	}

	/** 잠근 대신 만든 클랜 */
	public record ManagedClanRef(UUID id, String tag, String name) {
	}

	/** 넘겨받을 클랜 (일반 클랜, 심사 중 · 인증) */
	public record TargetClan(UUID id, String tag, String name, ClanStatus status, UUID leaderUserId) {
	}

	private final JdbcTemplate jdbc;

	public ManagedRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 구단들의 공고 — 최근 등록순 (숨김 · 마감 포함) */
	public List<PostingRow> postings(Collection<UUID> orgIds) {
		if (orgIds.isEmpty()) {
			return List.of();
		}
		return jdbc.query("""
				SELECT p.org_id, p.id, p.title,
				       CASE WHEN p.status = 'OPEN' AND (p.closes_at IS NULL OR p.closes_at > now())
				            THEN 'OPEN' ELSE 'CLOSED' END AS live_status,
				       p.hidden_at IS NOT NULL AS hidden, p.external_apply_url, p.source_url, p.permission_note,
				       p.created_at
				  FROM postings p
				 WHERE p.org_id = ANY (?::uuid[])
				 ORDER BY p.created_at DESC, p.id DESC""",
				(rs, i) -> new PostingRow(rs.getObject("org_id", UUID.class), rs.getObject("id", UUID.class),
						rs.getString("title"), PostingStatus.valueOf(rs.getString("live_status")), rs.getBoolean("hidden"),
						rs.getString("external_apply_url"), rs.getString("source_url"), rs.getString("permission_note"),
						instant(rs, "created_at")),
				(Object) orgIds.stream().map(UUID::toString).toArray(String[]::new));
	}

	/** 대신 만든 구단을 잠금 (넘겨주기 동시 실행 막기). 없거나 일반 구단이면 빈 값 (→ 404) */
	public Optional<ManagedOrgRef> lockManaged(UUID orgId) {
		return jdbc.query("SELECT id, name FROM orgs WHERE id = ? AND managed FOR UPDATE",
				(rs, i) -> new ManagedOrgRef(rs.getObject("id", UUID.class), rs.getString("name")), orgId)
				.stream().findFirst();
	}

	/** 이메일로 회원 + 그 회원의 구단 (구단 계정이 아니면 org 칸이 비어 있음) */
	public Optional<OrgAccount> findAccount(String email) {
		return jdbc.query("""
				SELECT u.id, u.role, u.status, o.id AS org_id, o.name, o.region IS NOT NULL AS registered,
				       o.discord, o.email AS org_email
				  FROM users u LEFT JOIN orgs o ON o.owner_user_id = u.id
				 WHERE u.email = ?""",
				(rs, i) -> new OrgAccount(rs.getObject("id", UUID.class), rs.getString("role"),
						User.Status.valueOf(rs.getString("status")), rs.getObject("org_id", UUID.class), rs.getString("name"),
						rs.getBoolean("registered"), rs.getString("discord"), rs.getString("org_email")),
				email).stream().findFirst();
	}

	/**
	 * 대신 올린 공고를 모두 가입한 구단으로 옮김. 지원 링크는 빼서(→ 사이트 안 지원) 연락처가 빈 공고는 그 구단 연락처로 채움.
	 * 원문 링크 · 허락 메모는 기록으로 남김 (응답엔 안 나감). 옮긴 수
	 */
	public int moveAll(UUID fromOrgId, UUID toOrgId, String discord, String email) {
		return jdbc.update("""
				UPDATE postings
				   SET org_id = ?, external_apply_url = NULL,
				       contact_discord = CASE WHEN contact_discord IS NULL AND contact_email IS NULL THEN ?
				                              ELSE contact_discord END,
				       contact_email   = CASE WHEN contact_discord IS NULL AND contact_email IS NULL THEN ?
				                              ELSE contact_email END
				 WHERE org_id = ?""", toOrgId, discord, email, fromOrgId);
	}

	/** 비운 대신 만든 구단 줄 지우기 */
	public void deleteOrg(UUID orgId) {
		jdbc.update("DELETE FROM orgs WHERE id = ? AND managed", orgId);
	}

	// ─────────── 클랜 (#112) ───────────

	/** 클랜들의 모집 글 — 최근 만든 순 (지운 글 빼고, 숨김 · 마감 · 임시저장 포함) */
	public List<RecruitRow> recruits(Collection<UUID> clanIds) {
		if (clanIds.isEmpty()) {
			return List.of();
		}
		return jdbc.query("""
				SELECT r.clan_id, r.id, r.title,
				       CASE WHEN r.status = 'OPEN' AND r.closes_at <= now() THEN 'CLOSED' ELSE r.status END AS live_status,
				       r.hidden_at IS NOT NULL AS hidden, r.closes_on, r.source_url, r.permission_note, r.created_at
				  FROM clan_recruits r
				 WHERE r.clan_id = ANY (?::uuid[]) AND r.deleted_at IS NULL
				 ORDER BY r.created_at DESC, r.id DESC""",
				(rs, i) -> new RecruitRow(rs.getObject("clan_id", UUID.class), rs.getObject("id", UUID.class),
						rs.getString("title"), RecruitStatus.valueOf(rs.getString("live_status")), rs.getBoolean("hidden"),
						rs.getObject("closes_on", LocalDate.class), rs.getString("source_url"),
						rs.getString("permission_note"), instant(rs, "created_at")),
				(Object) clanIds.stream().map(UUID::toString).toArray(String[]::new));
	}

	/** 대신 만든 클랜을 잠금 (넘겨주기 동시 실행 막기). 없거나 일반 클랜이면 빈 값 (→ 404) */
	public Optional<ManagedClanRef> lockManagedClan(UUID clanId) {
		return jdbc.query("SELECT id, tag::text AS tag, name FROM clans WHERE id = ? AND managed FOR UPDATE",
				(rs, i) -> new ManagedClanRef(rs.getObject("id", UUID.class), rs.getString("tag"),
						rs.getString("name")),
				clanId).stream().findFirst();
	}

	/**
	 * 태그로 넘겨받을 클랜 — 대신 만든 클랜은 빼고 심사 중 · 인증 클랜만 (uq_clans_tag 로 많아야 1곳). 대소문자 무시.
	 * 잠가서 넘겨주는 동안 해체 · 클랜장 위임과 겹치지 않게
	 */
	public Optional<TargetClan> lockTargetClan(String tag) {
		return jdbc.query("""
				SELECT id, tag::text AS tag, name, status, leader_user_id FROM clans
				 WHERE tag = ?::citext AND NOT managed AND status IN ('PENDING', 'APPROVED')
				 FOR UPDATE""",
				(rs, i) -> new TargetClan(rs.getObject("id", UUID.class), rs.getString("tag"), rs.getString("name"),
						ClanStatus.valueOf(rs.getString("status")), rs.getObject("leader_user_id", UUID.class)),
				tag).stream().findFirst();
	}

	/** 넘겨받는 클랜에 로고가 없으면 대신 만든 클랜 로고를 이어받음 (#118) */
	public void inheritLogo(UUID fromClanId, UUID toClanId) {
		jdbc.update("""
				UPDATE clans SET logo_url = (SELECT logo_url FROM clans WHERE id = ?)
				 WHERE id = ? AND logo_url IS NULL""", fromClanId, toClanId);
	}

	/**
	 * 대신 올린 모집 글을 모두 넘겨받을 클랜으로 옮김 (작성자 = 그 클랜장). 그 클랜에 게시 중 글이 이미 있으면
	 * 옮기는 게시 중 글은 마감으로 (클랜당 게시 중 1개 — uq_clan_recruits_open). 원문 링크 · 허락 메모는 기록으로 남김.
	 * 반환 [옮긴 수(지운 글 빼고), 마감으로 옮긴 수]
	 */
	public int[] moveRecruits(UUID fromClanId, UUID toClanId, UUID leaderUserId) {
		// 마감일이 지났는데 아직 OPEN 인 글 정리 (자리를 막지 않게)
		jdbc.update("""
				UPDATE clan_recruits SET status = 'CLOSED', closed_at = closes_at
				 WHERE clan_id IN (?, ?) AND status = 'OPEN' AND closes_at <= now()""", fromClanId, toClanId);
		int closed = 0;
		boolean targetOpen = Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM clan_recruits
				                WHERE clan_id = ? AND status = 'OPEN' AND deleted_at IS NULL)""", Boolean.class,
				toClanId));
		if (targetOpen) {
			closed = jdbc.update("""
					UPDATE clan_recruits SET status = 'CLOSED', closed_at = now()
					 WHERE clan_id = ? AND status = 'OPEN' AND deleted_at IS NULL""", fromClanId);
		}
		List<Boolean> moved = jdbc.queryForList("""
				UPDATE clan_recruits SET clan_id = ?, author_user_id = ?
				 WHERE clan_id = ?
				RETURNING deleted_at IS NULL""", Boolean.class, toClanId, leaderUserId, fromClanId);
		return new int[] { (int) moved.stream().filter(Boolean.TRUE::equals).count(), closed };
	}

	/** 비운 대신 만든 클랜 지우기 (게임 팀 먼저) */
	public void deleteClan(UUID clanId) {
		jdbc.update("DELETE FROM clan_teams WHERE clan_id = ? AND status = 'MANAGED'", clanId);
		jdbc.update("DELETE FROM clans WHERE id = ? AND managed", clanId);
	}

	private static Instant instant(ResultSet rs, String col) throws SQLException {
		Timestamp t = rs.getTimestamp(col);
		return t == null ? null : t.toInstant();
	}

}
