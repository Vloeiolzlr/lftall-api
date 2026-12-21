package com.lftall.application;

import static com.lftall.common.db.Jdbc.instant;
import static com.lftall.common.db.Jdbc.strings;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.posting.PostingKind;
import com.lftall.posting.PostingStatus;

/**
 * applications · application_notices 표 읽기 · 쓰기 (SQL 직접). snapshot(jsonb)은 JSON 문자열로 주고받음.
 * 지원 취소 = canceled_at 을 찍음 (줄은 남김). 취소 안 한 지원만 "지원 중" — 같은 공고에 하나 (uq_applications_active)
 * 비회원 지원(#231): player_user_id 없음 · guest = true. 같은 IP 횟수는 guest_ip_hash (하루마다 바뀌는 해시)로 셈
 */
@Repository
public class ApplicationRepository {

	/** 지원할 · 지원자를 볼 공고. status 는 지금 상태 (마감일 지남 → CLOSED) */
	record PostingRef(UUID id, PostingKind kind, UUID ownerUserId, PostingStatus status, boolean hidden, String questionsJson,
			List<String> positions) {
	}

	/** 지원하는 선수 프로필 (스냅샷 재료). 값은 DB 모양(OW2 · KR) */
	record ProfileRef(UUID id, String nickname, String game, String level, String region, List<String> roles,
			String position, String currentTier, String staffPosition, String staffCareer) {
	}

	/** 지원 한 줄. guest = 비회원 지원 (playerUserId 없음, #231) */
	record AppRow(UUID id, UUID postingId, UUID playerUserId, String message, String snapshotJson, ApplicationStatus status,
			String memo, Instant appliedAt, Instant canceledAt, String answersJson, Instant answersPurgedAt, boolean guest) {
	}

	/** 같은 IP(해시)의 최근 비회원 지원 수 — 10분 · 하루 */
	record GuestCounts(int lastTenMinutes, int lastDay) {
	}

	/** 지원자 목록 한 줄 = 지원 + 지금 연락처 */
	record ListRow(AppRow app, String email, String discord) {
	}

	/** 보낸 결과 알림 한 건 */
	record NoticeRow(UUID applicationId, String kind, Instant sentAt) {
	}

	private final JdbcTemplate jdbc;

	public ApplicationRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public Optional<PostingRef> findPosting(UUID postingId) {
		return jdbc.query("""
				SELECT p.id, p.kind, o.owner_user_id, p.questions, p.positions,
				       CASE WHEN p.status = 'OPEN' AND (p.closes_at IS NULL OR p.closes_at > now())
				            THEN 'OPEN' ELSE 'CLOSED' END AS live_status,
				       (p.hidden_at IS NOT NULL OR o.hidden_at IS NOT NULL) AS hidden
				FROM postings p JOIN orgs o ON o.id = p.org_id
				WHERE p.id = ?""",
				(rs, i) -> new PostingRef(rs.getObject("id", UUID.class), PostingKind.valueOf(rs.getString("kind")),
						rs.getObject("owner_user_id", UUID.class), PostingStatus.valueOf(rs.getString("live_status")),
						rs.getBoolean("hidden"), rs.getString("questions"),
						Arrays.asList((String[]) rs.getArray("positions").getArray())),
				postingId).stream().findFirst();
	}

	public Optional<ProfileRef> findProfile(UUID userId) {
		return jdbc.query("SELECT * FROM player_profiles WHERE user_id = ?",
				(rs, i) -> new ProfileRef(rs.getObject("id", UUID.class), rs.getString("nickname"),
						rs.getString("game"), rs.getString("level"), rs.getString("region"), strings(rs, "roles"),
						rs.getString("position"), rs.getString("current_tier"), rs.getString("staff_position"),
						rs.getString("staff_career")),
				userId).stream().findFirst();
	}

	/**
	 * 새 지원. 이미 지원 중이면 DuplicateKeyException (uq_applications_active).
	 * answersJson = 지원서 답 (질문 없는 공고면 null). 답이 있으면 동의 시각도 같이 찍음
	 */
	public AppRow insert(UUID postingId, UUID playerUserId, String message, String snapshotJson, String answersJson) {
		return jdbc.queryForObject("""
				INSERT INTO applications (posting_id, player_user_id, message, snapshot, answers, consented_at)
				VALUES (?, ?, ?, ?::jsonb, ?::jsonb, CASE WHEN ?::jsonb IS NULL THEN NULL ELSE now() END)
				RETURNING *""", this::map, postingId, playerUserId, message, snapshotJson, answersJson, answersJson);
	}

	/**
	 * 비회원 지원 (#231). 답은 꼭 있음 (질문 없는 공고는 서비스에서 막음) → 동의 시각도 같이 찍음.
	 * 같은 공고에 여러 번 낼 수 있음 (누군지 모르므로 uq_applications_active 에 안 걸림)
	 */
	public AppRow insertGuest(UUID postingId, String snapshotJson, String answersJson, byte[] ipHash) {
		return jdbc.queryForObject("""
				INSERT INTO applications (posting_id, player_user_id, guest, guest_ip_hash, message, snapshot, answers, consented_at)
				VALUES (?, NULL, true, ?, '', ?::jsonb, ?::jsonb, now())
				RETURNING *""", this::map, postingId, ipHash, snapshotJson, answersJson);
	}

	/** 같은 IP(해시)가 최근 10분 · 24시간에 낸 비회원 지원 수 */
	public GuestCounts guestCounts(byte[] ipHash) {
		return jdbc.queryForObject("""
				SELECT count(*) FILTER (WHERE applied_at > now() - interval '10 minutes') AS ten,
				       count(*) AS day
				  FROM applications
				 WHERE guest_ip_hash = ? AND applied_at > now() - interval '1 day'""",
				(rs, i) -> new GuestCounts(rs.getInt("ten"), rs.getInt("day")), ipHash);
	}

	/**
	 * 비회원이 FILE 답으로 낼 수 있는 파일인가 — 비회원이 올린(주인 없는) 지원서 파일이고, 아직 어느 지원에도 안 쓰임.
	 * id 는 무작위라 남의 파일을 짐작해 붙이기 어렵고, 한 번 쓰이면 다른 지원에 다시 못 씀
	 */
	public boolean isFreeGuestFile(UUID uploadId, String url) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM uploads
				                WHERE id = ? AND owner_user_id IS NULL AND purpose = 'APPLY_FILE' AND is_private)
				   AND NOT EXISTS (SELECT 1
				                     FROM applications a
				                     CROSS JOIN LATERAL jsonb_array_elements(a.answers) e
				                    WHERE a.answers IS NOT NULL AND e->>'type' = 'FILE'
				                      AND e->'values' @> jsonb_build_array(?::text))""",
				Boolean.class, uploadId, url));
	}

	/**
	 * 지원서 파일을 볼 수 있나 — 올린 본인, 또는 이 파일이 FILE 답에 든 지원(취소 안 함)을 받은 구단.
	 * 글 답에 주소를 적어 넣어도 안 열리게 FILE 답의 values 만 봄 (FILE 답은 낼 때 본인 파일인지 확인함)
	 */
	public boolean canViewApplyFile(UUID userId, UUID uploadId, String url) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM uploads WHERE id = ? AND owner_user_id = ? AND purpose = 'APPLY_FILE')
				    OR EXISTS (SELECT 1
				                 FROM applications a
				                 JOIN postings p ON p.id = a.posting_id
				                 JOIN orgs o ON o.id = p.org_id
				                 CROSS JOIN LATERAL jsonb_array_elements(a.answers) e
				                WHERE o.owner_user_id = ? AND a.canceled_at IS NULL AND a.answers IS NOT NULL
				                  AND e->>'type' = 'FILE' AND e->'values' @> jsonb_build_array(?::text))""",
				Boolean.class, uploadId, userId, userId, url));
	}

	/** 내가 이 공고에 지원 중인 건 (취소한 건 빼고) */
	public Optional<AppRow> findActive(UUID postingId, UUID playerUserId) {
		return jdbc.query("""
				SELECT * FROM applications
				WHERE posting_id = ? AND player_user_id = ? AND canceled_at IS NULL""",
				this::map, postingId, playerUserId).stream().findFirst();
	}

	/** 지원 취소 — 지원서 답도 바로 지움 (파일은 매일 정리 작업이). 바뀐 줄이 없으면 false (지원 중이 아님) */
	public boolean cancel(UUID postingId, UUID playerUserId) {
		return jdbc.update("""
				UPDATE applications
				   SET canceled_at = now(),
				       answers_purged_at = CASE WHEN answers IS NULL THEN answers_purged_at ELSE now() END,
				       answers = NULL
				WHERE posting_id = ? AND player_user_id = ? AND canceled_at IS NULL""",
				postingId, playerUserId) > 0;
	}

	/** 이 공고의 지원 중인 건 하나 + 줄 잠금 (상태를 동시에 바꿔 알림이 두 번 가지 않게) */
	public Optional<AppRow> lockActive(UUID postingId, UUID applicationId) {
		return jdbc.query("""
				SELECT * FROM applications
				WHERE id = ? AND posting_id = ? AND canceled_at IS NULL
				FOR UPDATE""", this::map, applicationId, postingId).stream().findFirst();
	}

	/** 지원자 목록 — 취소 빼고 최근 지원순. 연락처는 지금 값 (가입 이메일 · 연결한 디스코드) */
	/**
	 * 구단이 지원자 화면을 열었음 (#181) — 그 공고의 취소 안 한 지원 중 처음 보는 것에 org_viewed_at,
	 * 구단 계정의 그 공고 "새 지원자" · "검토 안 한 지원" 알림(같은 주소)을 읽음으로
	 */
	public void markOrgViewed(UUID postingId, UUID orgUserId) {
		jdbc.update("""
				UPDATE applications SET org_viewed_at = now()
				 WHERE posting_id = ? AND canceled_at IS NULL AND org_viewed_at IS NULL""", postingId);
		jdbc.update("""
				UPDATE notifications SET read_at = now()
				 WHERE user_id = ? AND kind = 'POSTING' AND read_at IS NULL AND href = ?""",
				orgUserId, "/me/org/postings/" + postingId + "/applicants");
	}

	/** 7일 넘게 검토 중인 지원 — 공고마다 묶음 (모집 중 · 숨기지 않음 · 대신 올린 공고 아님, #181) */
	public record Waiting(UUID postingId, int count) {
	}

	public List<Waiting> waitingReview(int days) {
		return jdbc.query("""
				SELECT a.posting_id, count(*) AS n
				  FROM applications a
				  JOIN postings p ON p.id = a.posting_id
				  JOIN orgs o ON o.id = p.org_id
				 WHERE a.status = 'REVIEW' AND a.canceled_at IS NULL AND a.review_reminded_at IS NULL
				   AND a.applied_at < now() - make_interval(days => ?)
				   AND p.status = 'OPEN' AND (p.closes_at IS NULL OR p.closes_at > now()) AND p.hidden_at IS NULL
				   AND o.owner_user_id IS NOT NULL
				 GROUP BY a.posting_id
				 ORDER BY a.posting_id""",
				(rs, i) -> new Waiting(rs.getObject("posting_id", UUID.class), rs.getInt("n")), days);
	}

	/** 알림 보낸 지원 표시 (위와 같은 조건, 그 공고만) */
	public int markReminded(UUID postingId, int days) {
		return jdbc.update("""
				UPDATE applications SET review_reminded_at = now()
				 WHERE posting_id = ? AND status = 'REVIEW' AND canceled_at IS NULL AND review_reminded_at IS NULL
				   AND applied_at < now() - make_interval(days => ?)""", postingId, days);
	}

	public List<ListRow> findByPosting(UUID postingId) {
		return jdbc.query("""
				SELECT a.*, u.email,
				       (SELECT i.handle FROM user_identities i
				        WHERE i.user_id = a.player_user_id AND i.provider = 'DISCORD' LIMIT 1) AS discord
				FROM applications a LEFT JOIN users u ON u.id = a.player_user_id
				WHERE a.posting_id = ? AND a.canceled_at IS NULL
				ORDER BY a.applied_at DESC, a.id DESC""",
				(rs, i) -> new ListRow(map(rs, i), rs.getString("email"), rs.getString("discord")), postingId);
	}

	/** 이 공고 지원들에 보낸 결과 알림 전체 (보낸 순) */
	public List<NoticeRow> findNotices(UUID postingId) {
		return jdbc.query("""
				SELECT n.application_id, n.kind, n.sent_at
				FROM application_notices n JOIN applications a ON a.id = n.application_id
				WHERE a.posting_id = ?
				ORDER BY n.sent_at, n.id""",
				(rs, i) -> new NoticeRow(rs.getObject("application_id", UUID.class), rs.getString("kind"),
						instant(rs, "sent_at")),
				postingId);
	}

	/** 마지막으로 보낸 결과 알림 (PASS · FAIL, 없으면 빈 값) */
	public Optional<String> lastNoticeKind(UUID applicationId) {
		return jdbc.queryForList("""
				SELECT kind FROM application_notices WHERE application_id = ?
				ORDER BY sent_at DESC, id DESC LIMIT 1""", String.class, applicationId).stream().findFirst();
	}

	public NoticeRow addNotice(UUID applicationId, String kind) {
		return jdbc.queryForObject("""
				INSERT INTO application_notices (application_id, kind) VALUES (?, ?)
				RETURNING application_id, kind, sent_at""",
				(rs, i) -> new NoticeRow(rs.getObject("application_id", UUID.class), rs.getString("kind"),
						instant(rs, "sent_at")),
				applicationId, kind);
	}

	public void updateStatus(UUID applicationId, ApplicationStatus status) {
		jdbc.update("UPDATE applications SET status = ? WHERE id = ?", status.name(), applicationId);
	}

	/** memo = null 이면 지움 */
	public void updateMemo(UUID applicationId, String memo) {
		jdbc.update("UPDATE applications SET memo = ? WHERE id = ?", memo, applicationId);
	}

	// ─────────── 안쪽 ───────────

	private AppRow map(ResultSet rs, int i) throws SQLException {
		return new AppRow(rs.getObject("id", UUID.class), rs.getObject("posting_id", UUID.class),
				rs.getObject("player_user_id", UUID.class), rs.getString("message"), rs.getString("snapshot"),
				ApplicationStatus.valueOf(rs.getString("status")), rs.getString("memo"), instant(rs, "applied_at"), instant(rs, "canceled_at"),
				rs.getString("answers"), instant(rs, "answers_purged_at"), rs.getBoolean("guest"));
	}

	/**
	 * 공고 마감 90일 지난 비회원 지원은 줄째 삭제 (#231 — 답 말고 남는 게 없음). 결과 알림 기록도 같이 지워짐 (CASCADE).
	 * 이틀 지난 비회원 지원의 IP 해시도 비움 (횟수 제한에만 씀). 지운 지원 수
	 */
	public int purgeOldGuests() {
		jdbc.update("""
				UPDATE applications SET guest_ip_hash = NULL
				 WHERE guest_ip_hash IS NOT NULL AND applied_at < now() - interval '2 days'""");
		return jdbc.update("""
				DELETE FROM applications a
				 USING postings p
				 WHERE p.id = a.posting_id AND a.guest
				   AND ((p.status = 'CLOSED' AND coalesce(p.closed_at, p.updated_at) < now() - interval '90 days')
				        OR p.closes_at < now() - interval '90 days')""");
	}

	/** 공고 마감 90일 지남 · 취소한 지원의 답을 비움 (ApplyAnswerPurgeJob, #102) — 지원 줄 · 스냅샷은 남김 */
	public int purgeOldAnswers() {
		return jdbc.update("""
				UPDATE applications a
				   SET answers = NULL, answers_purged_at = now()
				  FROM postings p
				 WHERE p.id = a.posting_id
				   AND a.answers IS NOT NULL
				   AND (a.canceled_at IS NOT NULL
				        OR (p.status = 'CLOSED' AND coalesce(p.closed_at, p.updated_at) < now() - interval '90 days')
				        OR p.closes_at < now() - interval '90 days')""");
	}

}
