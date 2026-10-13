package com.lftall.account;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 탈퇴 30일 뒤 개인정보 삭제 (6-9, #53). 회원 줄은 남기고 개인정보만 지움 — 대전 결과 · 신고 · 제재 · 처리 기록이
 * 이 회원을 가리키고 있어서 (2026-10-13 결정)
 */
@Repository
public class PurgeRepository {

	/** 지울 파일 (스토리지 키) */
	public record StoredFile(String key, boolean isPrivate) {
	}

	/** 지운 회원 이름 · 프로필 닉네임 앞부분 */
	static final String DELETED_NAME = "탈퇴한 회원";

	private final JdbcTemplate jdbc;

	public PurgeRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 탈퇴 대기 30일이 지난 회원 (오래된 순) */
	public List<UUID> due(int limit) {
		return jdbc.queryForList("""
				SELECT id FROM users
				 WHERE status = 'WITHDRAWING' AND withdraw_requested_at <= now() - interval '30 days'
				 ORDER BY withdraw_requested_at, id
				 LIMIT ?""", UUID.class, limit);
	}

	/** 잠그고 아직 지울 차례인지 다시 확인 (다른 서버가 먼저 지웠을 수도) */
	public boolean lockDue(UUID userId) {
		return !jdbc.queryForList("""
				SELECT id FROM users
				 WHERE id = ? AND status = 'WITHDRAWING' AND withdraw_requested_at <= now() - interval '30 days'
				   FOR UPDATE""", UUID.class, userId).isEmpty();
	}

	/**
	 * 구단 · 공고 · 받은 지원 · 인증 신청 삭제. 그 구단 · 공고의 미처리 신고는 "대상 삭제"로 닫음
	 * (공고를 지우면 지원 · 결과 알림 기록은 같이 지워짐 — ON DELETE CASCADE)
	 */
	public void deleteOrg(UUID userId) {
		jdbc.update("""
				UPDATE report_cases
				   SET status = 'CLOSED', action = 'DISMISS', decided_at = now(), decision_note = '회원 탈퇴로 대상 삭제'
				 WHERE status = 'OPEN'
				   AND ((kind = 'ORG' AND target_id IN (SELECT id FROM orgs WHERE owner_user_id = ?))
				     OR (kind = 'POSTING' AND target_id IN (SELECT p.id FROM postings p JOIN orgs o ON o.id = p.org_id
				                                             WHERE o.owner_user_id = ?)))""", userId, userId);
		jdbc.update("DELETE FROM org_verifications WHERE org_id IN (SELECT id FROM orgs WHERE owner_user_id = ?)", userId);
		jdbc.update("DELETE FROM postings WHERE org_id IN (SELECT id FROM orgs WHERE owner_user_id = ?)", userId);
		jdbc.update("DELETE FROM orgs WHERE owner_user_id = ?", userId);
	}

	/** 내 지원 내역 삭제 (합격 · 불합격 포함) */
	public void deleteApplications(UUID userId) {
		jdbc.update("DELETE FROM applications WHERE player_user_id = ?", userId);
	}

	/**
	 * 선수 프로필 내용 비우기. 줄은 남김 — 대전 명단 · 클랜 기록이 닉네임을 씀.
	 * 닉네임은 유일해야 해서 "탈퇴한 회원 #" + 회원 id 끝 8자리 (uuidv7 의 끝부분은 무작위)
	 */
	public void clearProfile(UUID userId) {
		jdbc.update("""
				UPDATE player_profiles
				   SET nickname = ? || ' #' || right(user_id::text, 8),
				       real_name = NULL, birth_year = NULL, staff_position = NULL, staff_career = NULL, staff_note = NULL,
				       picks = NULL, peak_tier = NULL, career = NULL, bio = NULL, team_history = '[]', awards = '[]',
				       links = '[]', avatar_url = NULL, highlight_thumb_url = NULL, open_to_offers = false,
				       listed = false, hidden_at = COALESCE(hidden_at, now()), hidden_reason = COALESCE(hidden_reason, ?)
				 WHERE user_id = ?""", DELETED_NAME, WithdrawRepository.HIDDEN_REASON, userId);
	}

	/** 올린 파일 목록 — 대전 결과 스크린샷(WAR_SHOT)은 대전 기록이라 남김 */
	public List<StoredFile> files(UUID userId) {
		return jdbc.query("SELECT storage_key, is_private FROM uploads WHERE owner_user_id = ? AND purpose <> 'WAR_SHOT'",
				(rs, i) -> new StoredFile(rs.getString(1), rs.getBoolean(2)), userId);
	}

	/** 파일 기록 삭제 (인증 서류 줄은 deleteOrg 가 먼저 지움) */
	public void deleteFiles(UUID userId) {
		jdbc.update("DELETE FROM uploads WHERE owner_user_id = ? AND purpose <> 'WAR_SHOT'", userId);
	}

	/** 로그인 연결(구글 · 디스코드) · 알림 설정 · 받은 알림 · 발송 기록 · 봇 초대 · 세션 */
	public void deleteAccountData(UUID userId) {
		for (String table : List.of("sessions", "user_identities", "alert_prefs", "notification_deliveries",
				"discord_bot_invites", "notifications")) {
			jdbc.update("DELETE FROM " + table + " WHERE user_id = ?", userId);
		}
	}

	/** 회원 줄 익명화 — 이메일을 바꿔서 같은 이메일로 다시 가입 가능 */
	public void anonymize(UUID userId) {
		jdbc.update("""
				UPDATE users
				   SET email = 'deleted-' || id || '@deleted.invalid', password_hash = NULL, display_name = ?,
				       marketing_opt_in = false, last_seen_at = NULL, status = 'DELETED', deleted_at = now()
				 WHERE id = ?""", DELETED_NAME, userId);
	}

}
