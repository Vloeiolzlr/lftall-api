package com.lftall.admin;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.auth.User.Role;

/** 회원 역할 바꾸기 (#144) — 지금 역할로 쌓인 활동 세기 · 예전 역할 줄 지우기 · 구단 줄 만들기. SQL 은 JdbcTemplate 로 직접 */
@Repository
public class MemberRoleRepository {

	private final JdbcTemplate jdbc;

	public MemberRoleRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 지금 역할 (FOR UPDATE 는 MemberRepository.lock 이 users 줄에 걸어 둠) */
	public Role role(UUID userId) {
		return Role.valueOf(jdbc.queryForObject("SELECT role FROM users WHERE id = ?", String.class, userId));
	}

	/** 선수 활동 — 있는 것만 "프로필 저장" · "지원 2건" … 모양으로. 비어 있으면 바꿔도 됨 */
	public List<String> playerActivity(UUID userId) {
		var out = new ArrayList<String>();
		if (Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM player_profiles WHERE user_id = ? AND first_saved_at IS NOT NULL)",
				Boolean.class, userId))) {
			out.add("프로필 저장");
		}
		count(out, "지원", "SELECT count(*) FROM applications WHERE player_user_id = ?", userId);
		count(out, "클랜장", "SELECT count(*) FROM clans WHERE leader_user_id = ?", userId);
		count(out, "클랜 소속", "SELECT count(*) FROM clan_members WHERE user_id = ?", userId);
		count(out, "클랜 심사 신청", "SELECT count(*) FROM clan_reviews WHERE applicant_user_id = ?", userId);
		count(out, "클랜 모집 글", "SELECT count(*) FROM clan_recruits WHERE author_user_id = ?", userId);
		count(out, "게시판 글", "SELECT count(*) FROM board_posts WHERE author_user_id = ?", userId);
		count(out, "신청함", "SELECT count(*) FROM requests WHERE from_user_id = ? OR to_user_id = ?", userId, userId);
		return out;
	}

	/** 구단 활동 — 올린 공고 · 인증 신청 */
	public List<String> orgActivity(UUID userId) {
		var out = new ArrayList<String>();
		count(out, "공고", """
				SELECT count(*) FROM postings p JOIN orgs o ON o.id = p.org_id WHERE o.owner_user_id = ?""", userId);
		count(out, "구단 인증 신청", """
				SELECT count(*) FROM org_verifications v JOIN orgs o ON o.id = v.org_id WHERE o.owner_user_id = ?""",
				userId);
		return out;
	}

	/** 주최자 활동 — 올린 대회 글 (#146, 승인 대기 · 반려 포함) */
	public List<String> hostActivity(UUID userId) {
		var out = new ArrayList<String>();
		count(out, "대회 글", "SELECT count(*) FROM tournaments WHERE user_id = ?", userId);
		return out;
	}

	/** 활동 없는 선수 프로필 줄 지우기 (사진은 UnusedUploadPurgeJob 이 정리) */
	public void deletePlayerProfile(UUID userId) {
		jdbc.update("DELETE FROM player_profiles WHERE user_id = ?", userId);
	}

	/** 활동 없는 구단 줄 지우기 (로고는 UnusedUploadPurgeJob 이 정리) */
	public void deleteOrg(UUID userId) {
		jdbc.update("DELETE FROM orgs WHERE owner_user_id = ?", userId);
	}

	/** 구단 줄 — 가입 때처럼 이름만, 게임은 비워 둠 (회원이 구단 정보에서 고름) */
	public void insertOrg(UUID userId, String name) {
		jdbc.update("INSERT INTO orgs (owner_user_id, name) VALUES (?, ?)", userId, name);
	}

	public void setRole(UUID userId, Role role) {
		jdbc.update("UPDATE users SET role = ? WHERE id = ?", role.name(), userId);
	}

	public String displayName(UUID userId) {
		return jdbc.queryForObject("SELECT display_name FROM users WHERE id = ?", String.class, userId);
	}

	private void count(List<String> out, String label, String sql, Object... args) {
		Long n = jdbc.queryForObject(sql, Long.class, args);
		if (n != null && n > 0) {
			out.add(label + " " + n + "건");
		}
	}

}
