package com.lftall.account;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.auth.User;

/**
 * 탈퇴 대기로 바꿀 때 정리 (6-9, #53). 본인 탈퇴(DELETE /api/me)와 관리자 탈퇴 처리(6-5)가 같이 씀.
 * 알림은 보내지 않음 — 받는 쪽 신청함에는 "마감 · 취소"로 보임 (2026-10-13 결정)
 */
@Repository
public class WithdrawRepository {

	/** 숨김 사유 (관리자 화면에 보임) */
	static final String HIDDEN_REASON = "회원 탈퇴";

	private final JdbcTemplate jdbc;

	public WithdrawRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 회원 상태를 잠그고 읽음. 없으면 빈 값 */
	public Optional<User.Status> lockStatus(UUID userId) {
		return jdbc.queryForList("SELECT status FROM users WHERE id = ? FOR UPDATE", String.class, userId).stream()
				.findFirst().map(User.Status::valueOf);
	}

	/** 심사 중 · 인증된 클랜의 클랜장인지 (반려 · 해체된 클랜은 상관없음) */
	public boolean leadsClan(UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM clans WHERE leader_user_id = ? AND status IN ('PENDING', 'APPROVED'))""",
				Boolean.class, userId));
	}

	/** 탈퇴 대기 + 로그인 세션 모두 끊기 (정지 정보는 지움) */
	public void markWithdrawing(UUID userId) {
		jdbc.update("""
				UPDATE users SET status = 'WITHDRAWING', withdraw_requested_at = now(), suspend_perm = false,
				                 suspended_until = NULL
				 WHERE id = ?""", userId);
		jdbc.update("DELETE FROM sessions WHERE user_id = ?", userId);
	}

	/** 심사 중 · 보류 지원 취소 (합격 · 불합격은 그대로, 30일 뒤 삭제) */
	public void cancelApplications(UUID userId) {
		jdbc.update("""
				UPDATE applications SET canceled_at = now()
				 WHERE player_user_id = ? AND canceled_at IS NULL AND status IN ('REVIEW', 'HOLD')""", userId);
	}

	/** 보낸 대기 신청 철회 (클랜 가입 · 대전 · 용병 · 클랜대전) + 받은 대기 신청 마감 */
	public void closeRequests(UUID userId) {
		jdbc.update("""
				UPDATE requests SET status = 'CANCELED', decided_at = now(), to_unread = false
				 WHERE from_user_id = ? AND status = 'PENDING'""", userId);
		jdbc.update("""
				UPDATE requests SET status = 'CLOSED', decided_at = now(), from_unread = true
				 WHERE to_user_id = ? AND status = 'PENDING'""", userId);
	}

	/** 내가 쓴 열린 게시판 글 마감 + 그 글에 온 대기 신청 마감 (탈퇴 대기 동안 글은 404 — BoardRepository) */
	public void closeBoardPosts(UUID userId) {
		jdbc.update("""
				UPDATE requests SET status = 'CLOSED', decided_at = now(), from_unread = true
				 WHERE status = 'PENDING'
				   AND board_post_id IN (SELECT id FROM board_posts WHERE author_user_id = ? AND status = 'OPEN')""",
				userId);
		jdbc.update("UPDATE board_posts SET status = 'CLOSED', closed_at = now() WHERE author_user_id = ? AND status = 'OPEN'",
				userId);
	}

	/**
	 * 클랜 나가기 (클랜장 줄은 그대로). 팀장이던 팀은 클랜장에게 (4-3 내보내기와 같음),
	 * clan_members 를 지우면 팀 명단(clan_team_members)도 같이 빠짐
	 */
	public void leaveClans(UUID userId) {
		jdbc.update("""
				UPDATE clan_teams t SET lead_user_id = c.leader_user_id
				  FROM clans c
				 WHERE c.id = t.clan_id AND t.lead_user_id = ? AND c.leader_user_id <> t.lead_user_id""", userId);
		jdbc.update("DELETE FROM clan_members WHERE user_id = ? AND role <> 'LEADER'", userId);
	}

	/** 내가 쓴 클랜 모집 글 숨김 (게시 중이면 마감도 — 클랜당 게시 중 글 1개라서) */
	public void hideRecruits(UUID userId) {
		jdbc.update("""
				UPDATE clan_recruits
				   SET status = CASE WHEN status = 'OPEN' THEN 'CLOSED' ELSE status END,
				       closed_at = CASE WHEN status = 'OPEN' THEN now() ELSE closed_at END,
				       hidden_at = COALESCE(hidden_at, now()), hidden_reason = COALESCE(hidden_reason, ?)
				 WHERE author_user_id = ? AND deleted_at IS NULL""", HIDDEN_REASON, userId);
	}

	/** 선수 프로필 숨김 (이미 신고로 숨겼으면 그 시각 · 사유 그대로) */
	public void hideProfile(UUID userId) {
		jdbc.update("""
				UPDATE player_profiles SET hidden_at = COALESCE(hidden_at, now()), hidden_reason = COALESCE(hidden_reason, ?)
				 WHERE user_id = ?""", HIDDEN_REASON, userId);
	}

	/** 구단 숨김 (공고도 같이 안 보임) + 열린 공고 마감 */
	public void hideOrg(UUID userId) {
		jdbc.update("""
				UPDATE postings SET status = 'CLOSED', closed_at = now()
				 WHERE status = 'OPEN' AND org_id IN (SELECT id FROM orgs WHERE owner_user_id = ?)""", userId);
		jdbc.update("""
				UPDATE orgs SET hidden_at = COALESCE(hidden_at, now()), hidden_reason = COALESCE(hidden_reason, ?)
				 WHERE owner_user_id = ?""", HIDDEN_REASON, userId);
	}

}
