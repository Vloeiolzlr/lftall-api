package com.lftall.tournament;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 대회 게시판 요청 · 응답 (#146). 프론트 src/lib/tournaments.ts 는 웹 이슈에서 이 이름 · 모양으로 만듦.
 * - game: OW2 · VAL · LOL · ETC (ETC 면 gameName 에 게임 이름)
 * - badge: HOST(운영진 등록) · REPORT(회원 등록)
 * - closed: 신청 마감이 지났거나 대회 취소 → 화면은 "마감" (취소면 canceled 도 true)
 * - 시간은 전부 UTC ISO 8601
 * - images = 이미지 0~3장, 올린 순서 (#148). posterUrl 은 옛 웹 화면용 첫 장 (요청은 images 가 없을 때만 봄)
 * - prize · conditions = 편집기 서식(HTML, #148). 목록 카드의 prize 는 서식을 뺀 글
 * - hostName = 주최(필수) · organizerName = 주관(선택) · sponsorName = 후원(선택) (#165).
 *   posterName = 올린 사람 이름 — 운영진 등록(HOST) 글만, 상세에서만. 빈 값은 응답에서 빠짐
 */
public final class TournamentDtos {

	private TournamentDtos() {
	}

	// ─────────── 요청 ───────────

	/** POST /api/tournaments · PATCH /api/tournaments/{id} — 수정도 전체를 보냄 */
	public record TournamentForm(String title, String game, String gameName, String hostName, String sourceUrl,
			String signupUrl, Instant signupEndsAt, Instant startsAt, Instant endsAt, String prize, String conditions,
			String body, String posterUrl, List<String> images, String tipId, String organizerName,
			String sponsorName) {
	}

	/** POST /api/tournaments/tips — 원문 링크(https 필수)만, 게임 · 메모(200자)는 선택 (#150) */
	public record TipForm(String sourceUrl, String game, String memo) {
	}

	public record Created(String id) {
	}

	// ─────────── 응답 ───────────

	/** 목록 카드 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record TournamentCard(String id, String badge, String title, String game, String gameName,
			String hostName, Instant signupEndsAt, Instant startsAt, Instant endsAt, String prize, String posterUrl,
			List<String> images, boolean closed, boolean canceled, Instant createdAt) {
	}

	/**
	 * 상세. status · rejectReason · hidden · mine 은 등록자 본인(또는 관리자)이 볼 때만.
	 * signupUrl 이 없으면 화면은 원문 링크로 보냄
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record TournamentDetail(String id, String badge, String title, String game, String gameName,
			String hostName, String sourceUrl, String signupUrl, Instant signupEndsAt, Instant startsAt,
			Instant endsAt, String prize, String conditions, String body, String posterUrl, List<String> images,
			boolean closed, boolean canceled, Instant createdAt, Instant updatedAt, String status, String rejectReason,
			Boolean hidden, Boolean mine, String organizerName, String sponsorName, String posterName) {
	}

	/**
	 * GET /api/tournaments/tips/me 한 줄 (#150). status = OPEN(확인 중) · USED(글로 올라감, tournamentId) ·
	 * CLOSED(올리지 않음, closeReason)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record MyTip(String id, String sourceUrl, String game, String memo, String status, String tournamentId,
			String closeReason, Instant createdAt) {
	}

	/** GET /api/tournaments/me 한 줄 — 상태(PENDING · APPROVED · REJECTED) · 반려 사유 · 숨김 포함 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record MyTournament(String id, String badge, String title, String game, String gameName,
			Instant signupEndsAt, String status, String rejectReason, boolean hidden, boolean closed,
			boolean canceled, Instant createdAt) {
	}

}
