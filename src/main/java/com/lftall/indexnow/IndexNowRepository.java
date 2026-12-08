package com.lftall.indexnow;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * IndexNow 로 보낼 주소 고르기 · 보낸 시각 기록 (#185).
 * 공개 화면과 같은 규칙으로 "지금 누구나 볼 수 있는 글"만 고르고, sent_until 이후에 바뀐 것만 (updated_at 기준).
 * 조회수만 오를 땐 updated_at 이 안 바뀌어요 (V8 · V9 · V39 · V48 트리거).
 */
@Repository
public class IndexNowRepository {

	/** 바뀐 글 한 줄 — path 는 한국어 주소 (/postings/{id} 등) */
	public record Changed(String path, Instant updatedAt) {
	}

	public record State(Instant sentUntil) {
	}

	/**
	 * 공개 글만. 화면 목록 조건과 같게:
	 * 공고 = 모집 중 · 안 숨김 / 클랜원 모집 = 인증 클랜 · 모집 중 · 안 숨김 · 안 지움 / 대회 = 승인 · 안 숨김 /
	 * 공지 = 게시 중 / 선수 = 선수 찾기에 나오는 사람 / 구단 = 등록 마침 · 안 숨김 / 클랜 = 인증
	 */
	private static final String CHANGED = """
			SELECT path, updated_at FROM (
			  SELECT '/postings/' || p.id AS path, p.updated_at FROM postings p
			   WHERE p.status = 'OPEN' AND p.hidden_at IS NULL
			  UNION ALL
			  SELECT '/clans/recruit/' || r.id, r.updated_at FROM clan_recruits r JOIN clans c ON c.id = r.clan_id
			   WHERE c.status = 'APPROVED' AND r.status = 'OPEN' AND r.hidden_at IS NULL AND r.deleted_at IS NULL
			  UNION ALL
			  SELECT '/tournaments/' || t.id, t.updated_at FROM tournaments t
			   WHERE t.status = 'APPROVED' AND t.hidden_at IS NULL
			  UNION ALL
			  SELECT '/notices/' || n.id, n.updated_at FROM notices n
			   WHERE n.status = 'PUBLISHED'
			  UNION ALL
			  SELECT '/players/' || pp.id, pp.updated_at FROM player_profiles pp JOIN users u ON u.id = pp.user_id
			   WHERE pp.listed AND pp.hidden_at IS NULL AND pp.open_to_offers AND (pp.managed OR u.status = 'ACTIVE')
			  UNION ALL
			  SELECT '/orgs/' || o.id, o.updated_at FROM orgs o
			   WHERE o.hidden_at IS NULL AND o.region IS NOT NULL
			  UNION ALL
			  SELECT '/clans/' || c.id, c.updated_at FROM clans c
			   WHERE c.status = 'APPROVED'
			) x
			WHERE updated_at > ? AND updated_at <= ?
			ORDER BY updated_at, path
			LIMIT ?""";

	private final JdbcTemplate jdbc;

	public IndexNowRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public State state() {
		return jdbc.queryForObject("SELECT sent_until FROM indexnow_state WHERE id = 1",
				(rs, i) -> new State(rs.getTimestamp(1).toInstant()));
	}

	/** DB 시계 기준 지금 (앱 서버 시계가 조금 달라도 updated_at 과 맞게) */
	public Instant dbNow() {
		return jdbc.queryForObject("SELECT now()", Timestamp.class).toInstant();
	}

	/** after < updated_at <= until 인 공개 글, 오래된 순으로 limit 개까지 */
	public List<Changed> changed(Instant after, Instant until, int limit) {
		return jdbc.query(CHANGED, (rs, i) -> new Changed(rs.getString(1), rs.getTimestamp(2).toInstant()),
				Timestamp.from(after), Timestamp.from(until), limit);
	}

	/** 보냄 — 다음 차례는 sentUntil 이후부터 */
	public void sent(Instant sentUntil, int count, Instant now) {
		jdbc.update("UPDATE indexnow_state SET sent_until = ?, last_sent = ?, last_run_at = ?, last_error = NULL WHERE id = 1",
				Timestamp.from(sentUntil), count, Timestamp.from(now));
	}

	/** 실패 — sent_until 은 그대로 (다음 차례에 같은 글을 다시) */
	public void failed(String error, Instant now) {
		jdbc.update("UPDATE indexnow_state SET last_run_at = ?, last_error = ? WHERE id = 1", Timestamp.from(now),
				error.length() > 500 ? error.substring(0, 500) : error);
	}
}
