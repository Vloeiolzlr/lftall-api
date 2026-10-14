package com.lftall.board;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 대전 게시판 요청 · 응답 — 프론트 src/lib/clan-board.ts 와 같은 이름 · 모양.
 * 2026-10-12 결정(#29)으로 바뀐 점 (프론트는 7단계에서):
 * - 요청에 game 추가 (코드 OW2 · VAL · LOL 또는 표시값)
 * - BoardPost: when → startsAt (UTC ISO), meta → format, authorMeta → rank(클랜 글) · warMatches(선수 글), game · server 코드 추가
 * - BoardViewer.clan.rank 는 숫자 (배치 중 0)
 * - BoardGameData.cfg 는 { game, server } 코드만 (로고 · 안내 문구는 프론트 상수)
 * 7-6 프론트 연결(#65)에서 BoardPost.href 추가 (신청함 InboxItem.href 와 같은 규칙)
 */
public final class BoardDtos {

	private BoardDtos() {
	}

	// ─────────── 요청 ───────────

	/**
	 * POST /api/board · PATCH /api/board/{id}. needs 대신 positions 로 보내도 됨 (API.md 이름).
	 * roster 는 [닉네임, 포지션, 티어] — 상대 구함 5명 이상 · 용병 구함 1명 이상. minTier 는 용병 구함만
	 */
	public record PostForm(String game, String kind, String title, List<String> needs, List<String> positions,
			Instant startsAt, String format, String body, List<List<String>> roster, String minTier) {

		List<String> wanted() {
			return needs != null ? needs : positions;
		}
	}

	/** POST /api/board/{id}/apply — position 은 용병 구함에 신청할 때 필수 */
	public record ApplyForm(String position, String message) {
	}

	public record Created(String id) {
	}

	// ─────────── 응답 ───────────

	/**
	 * 게시판 글 하나. author · tag 는 클랜 글이면 클랜 이름 · 태그, 선수 글이면 닉네임 · "".
	 * rank 는 클랜 글만 (그 리그 안 레이팅 순위, 배치 중 0), warMatches 는 선수 글만 (클랜대전 출전 수).
	 * mine · promo 는 로그인했을 때 true 인 것만. href = 작성자 화면 (클랜 글 /clans/{id} · 선수 글 /players/{id})
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record BoardPost(String id, String kind, String game, String server, String league, String title,
			Instant startsAt, long hoursLeft, String format, List<String> needs, String body, String author,
			String tag, Integer rank, Integer warMatches, List<List<String>> roster, String minTier,
			List<String> mercTier, Boolean mine, Boolean promo, String href) {
	}

	/** 보는 사람 — 클랜장 · 운영진 · 팀장이면 clan (그 게임 팀), 아니면 null. tiers 는 프로필의 포지션별 티어 */
	public record BoardViewer(String name, ViewerClan clan, Map<String, String> tiers, String bestTier) {
	}

	/** league 는 게시판 리그 (배치 중이면 명단 평균 티어로 정한 임시 리그), rank 는 리그 안 순위 (배치 중 0) */
	public record ViewerClan(String tag, String name, String league, int rank, List<List<String>> roster) {
	}

	/** GET /api/board/games 한 칸 — cfg 는 게임 · 서버 코드 */
	public record BoardGameData(BoardCfg cfg, List<BoardPost> posts, BoardViewer viewer) {
	}

	public record BoardCfg(String game, String server) {
	}

}
