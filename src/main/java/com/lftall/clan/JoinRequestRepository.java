package com.lftall.clan;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.inbox.RequestStatus;

/**
 * 클랜 가입 신청 = requests 표의 kind 'JOIN' 줄 (clan_team_id = 들어가려는 팀, to_clan_id = 받는 클랜).
 * 모집 글로 들어온 신청은 clan_team_id 대신 recruit_id (팀 지정 없음, 관심 게임은 payload.interestGames) — #23.
 * 팀마다 대기 신청 1개는 uq_requests_team_join, 모집 글마다 1개는 uq_requests_recruit 이 막음. 48시간 답이 없으면 CLOSED (expires_at, JoinRequestExpireJob).
 * 신청 시점 티어 · 게임은 payload 에 사본으로.
 */
@Repository
public class JoinRequestRepository {

	/** 대기 시간 — BACKEND.md 4장 "받은 신청은 48시간 답이 없으면 자동 마감" */
	static final String EXPIRES_IN = "48 hours";

	/**
	 * 신청 1건. pending = 대기 중이고 아직 기한 안 지남.
	 * 모집 글 신청이면 teamId · game 은 null, interestGames = 관심 게임 코드 (팀 신청이면 빈 목록)
	 */
	record JoinRow(UUID id, UUID clanId, UUID teamId, String game, UUID fromUserId, String position, String tier,
			boolean pending, List<String> interestGames) {
	}

	/** 클랜장 · 운영진이 보는 대기 신청 한 줄 (game 은 코드, 모집 글 신청이면 null) */
	record PendingRow(UUID id, UUID playerId, String nickname, String position, String tier, Instant createdAt,
			String message, String game) {
	}

	private final JdbcTemplate jdbc;

	public JoinRequestRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 연결한 디스코드가 있는지 (신청 조건) */
	public boolean discordLinked(UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM user_identities WHERE user_id = ? AND provider = 'DISCORD')",
				Boolean.class, userId));
	}

	/**
	 * 신청 1건 (PENDING, 48시간 뒤 만료). 같은 팀에 대기 신청이 있으면 uq_requests_team_join 에 걸림
	 * (DuplicateKeyException). 기한이 지났는데 아직 정리 안 된 내 신청은 먼저 CLOSED 로 바꿔 둠
	 */
	public UUID insert(UUID clanId, UUID teamId, String game, UUID userId, String position, String tier,
			String message) {
		jdbc.update("""
				UPDATE requests SET status = 'CLOSED', decided_at = now(), from_unread = true
				WHERE kind = 'JOIN' AND clan_team_id = ? AND from_user_id = ? AND status = 'PENDING'
				  AND expires_at <= now()""", teamId, userId);
		return jdbc.queryForObject("""
				INSERT INTO requests (kind, from_user_id, to_clan_id, clan_team_id, position, message, payload, expires_at)
				VALUES ('JOIN', ?, ?, ?, ?, ?, jsonb_build_object('game', ?::text, 'tier', ?::text),
				        now() + ?::interval)
				RETURNING id""", UUID.class, userId, clanId, teamId, position, message, game, tier, EXPIRES_IN);
	}

	/**
	 * 모집 글로 신청 1건 (PENDING, 48시간 뒤 만료). 같은 글에 대기 신청이 있으면 uq_requests_recruit 에 걸림
	 * (DuplicateKeyException). position · tier 는 신청 시점 프로필 사본, interestGames 는 게임 코드
	 */
	public UUID insertRecruit(UUID clanId, UUID recruitId, UUID userId, String position, String tier, String message,
			List<String> interestGames) {
		jdbc.update("""
				UPDATE requests SET status = 'CLOSED', decided_at = now(), from_unread = true
				WHERE kind = 'JOIN' AND recruit_id = ? AND from_user_id = ? AND status = 'PENDING'
				  AND expires_at <= now()""", recruitId, userId);
		return jdbc.queryForObject("""
				INSERT INTO requests (kind, from_user_id, to_clan_id, recruit_id, position, message, payload, expires_at)
				VALUES ('JOIN', ?, ?, ?, ?, ?,
				        jsonb_build_object('tier', ?::text, 'interestGames', to_jsonb(?::text[])),
				        now() + ?::interval)
				RETURNING id""", UUID.class, userId, clanId, recruitId, position, message, tier,
				interestGames.toArray(String[]::new), EXPIRES_IN);
	}

	/** 이 모집 글로 보낸 내 대기 신청 취소. 바뀐 줄 수 */
	public int cancelMineForRecruit(UUID recruitId, UUID userId) {
		return jdbc.update("""
				UPDATE requests SET status = 'CANCELED', decided_at = now()
				WHERE kind = 'JOIN' AND recruit_id = ? AND from_user_id = ? AND status = 'PENDING'
				  AND expires_at > now()""", recruitId, userId);
	}

	/** 이 클랜의 그 게임 팀 명단에 이미 있는지 (모집 글 신청 승인 때 건너뛰기용) */
	public boolean inThisClanGame(UUID clanId, UUID userId, String game) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM clan_team_members WHERE clan_id = ? AND user_id = ? AND game = ?)",
				Boolean.class, clanId, userId, game));
	}

	/** 이 클랜으로 보낸 내 대기 신청을 모두 취소 (모집 글 신청 포함). 바뀐 줄 수 */
	public int cancelMine(UUID clanId, UUID userId) {
		return jdbc.update("""
				UPDATE requests SET status = 'CANCELED', decided_at = now()
				WHERE kind = 'JOIN' AND to_clan_id = ? AND from_user_id = ? AND status = 'PENDING'
				  AND expires_at > now()""", clanId, userId);
	}

	/** 이 클랜이 받은 신청 1건 — 승인 · 거절이 겹치지 않게 잠금 (FOR UPDATE) */
	public Optional<JoinRow> lock(UUID requestId, UUID clanId) {
		return jdbc.query("""
				SELECT r.id, r.to_clan_id, r.clan_team_id, t.game, r.from_user_id, r.position,
				       r.payload ->> 'tier' AS tier,
				       (r.status = 'PENDING' AND r.expires_at > now()) AS pending,
				       ARRAY(SELECT jsonb_array_elements_text(coalesce(r.payload -> 'interestGames', '[]'))) AS interest
				FROM requests r LEFT JOIN clan_teams t ON t.id = r.clan_team_id
				WHERE r.id = ? AND r.to_clan_id = ? AND r.kind = 'JOIN'
				FOR UPDATE OF r""",
				(rs, i) -> new JoinRow(rs.getObject("id", UUID.class), rs.getObject("to_clan_id", UUID.class),
						rs.getObject("clan_team_id", UUID.class), rs.getString("game"),
						rs.getObject("from_user_id", UUID.class), rs.getString("position"), rs.getString("tier"),
						rs.getBoolean("pending"), Arrays.asList((String[]) rs.getArray("interest").getArray())),
				requestId, clanId).stream().findFirst();
	}

	/** 승인 · 거절 결과 (ACCEPTED · DECLINED). 신청자에게 안 읽음 표시 — 알림 · DM 발송은 5단계 */
	public void decide(UUID requestId, RequestStatus status) {
		jdbc.update("""
				UPDATE requests SET status = ?, decided_at = now(), from_unread = true, to_unread = false
				WHERE id = ?""", status.name(), requestId);
	}

	/** 승인된 사람이 같은 게임으로 다른 클랜 · 팀에 넣어 둔 대기 신청 → CLOSED (게임마다 클랜 1곳) */
	public List<UUID> closeOthersForGame(UUID userId, String game, UUID exceptId) {
		return jdbc.queryForList("""
				UPDATE requests r SET status = 'CLOSED', decided_at = now(), from_unread = true
				FROM clan_teams t
				WHERE t.id = r.clan_team_id AND t.game = ? AND r.kind = 'JOIN' AND r.from_user_id = ?
				  AND r.status = 'PENDING' AND r.id <> ?
				RETURNING r.id""", UUID.class, game, userId, exceptId);
	}

	/** 클랜장 · 운영진이 보는 대기 신청 — 최신순 */
	public List<PendingRow> pending(UUID clanId) {
		return jdbc.query("""
				SELECT r.id, p.id AS player_id, p.nickname::text AS nickname, coalesce(r.position, '') AS position,
				       coalesce(r.payload ->> 'tier', '') AS tier, r.created_at, r.message, t.game
				FROM requests r
				LEFT JOIN clan_teams t ON t.id = r.clan_team_id
				JOIN player_profiles p ON p.user_id = r.from_user_id
				WHERE r.kind = 'JOIN' AND r.to_clan_id = ? AND r.status = 'PENDING' AND r.expires_at > now()
				ORDER BY r.created_at DESC, r.id""",
				(rs, i) -> new PendingRow(rs.getObject("id", UUID.class), rs.getObject("player_id", UUID.class),
						rs.getString("nickname"), rs.getString("position"), rs.getString("tier"),
						rs.getObject("created_at", OffsetDateTime.class).toInstant(), rs.getString("message"),
						rs.getString("game")),
				clanId);
	}

	/** 기한(48시간)이 지난 대기 신청 → CLOSED. 마감된 신청 id (JoinRequestExpireJob) */
	public List<UUID> closeExpired() {
		return jdbc.queryForList("""
				UPDATE requests SET status = 'CLOSED', decided_at = now(), from_unread = true
				WHERE kind = 'JOIN' AND status = 'PENDING' AND expires_at <= now()
				RETURNING id""", UUID.class);
	}

}
