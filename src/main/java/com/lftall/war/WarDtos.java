package com.lftall.war;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lftall.clan.ClanDtos.Record;

/**
 * 클랜대전 요청 · 응답 — 프론트 src/lib/clan-war.ts 와 같은 이름 · 모양.
 * 2026-10-12 결정(#25)으로 바뀐 점: when · date 는 UTC ISO 시각, record 는 { w, l },
 * WarTeam 에 league(null = 배치 중) · placementPlayed 추가, opponents 는 항상 [] (상대 찾기는 대전 게시판에서만).
 * 4-6(#27) 에서 req · noShow 채움, 소명 요청(ExplainForm) 추가.
 * 7-6 프론트 연결(#65)에서 noShowBy · explainUntil · explained 추가 (신고당한 팀이 소명 버튼을 띄우도록)
 */
public final class WarDtos {

	private WarDtos() {
	}

	// ─────────── 요청 ───────────

	/** PUT /api/clan-wars/{id}/lineup — 팀 명단의 닉네임, 포지션마다 앞에 온 사람이 주전 */
	public record LineupForm(List<String> members) {
	}

	/** POST /api/clan-wars/{id}/report — 우리 기준 스코어 "3 : 2" + 스크린샷(WAR_SHOT) 5장까지 */
	public record ReportForm(String score, List<String> screenshots) {
	}

	/** POST /api/clan-wars/{id}/reschedule — 받은 신청이면 역제안, 잡힌 경기면 일정 변경 요청. at 은 UTC ISO 시각 */
	public record RescheduleForm(Instant at, String message) {
	}

	/** POST /api/clan-wars/{id}/cancel-request — 사유 (CANCEL_REASONS 중 하나 또는 직접 쓴 글) */
	public record CancelForm(String reason) {
	}

	/** POST /api/clan-wars/{id}/request/answer — 상대가 보낸 변경 · 취소 요청에 동의(true) · 거절(false) */
	public record AnswerForm(Boolean accept) {
	}

	/** POST /api/clan-wars/{id}/no-show — 설명 + 스크린샷(WAR_SHOT) 1 ~ 5장 */
	public record NoShowForm(String text, List<String> screenshots) {
	}

	/** POST /api/clan-wars/{id}/no-show/explain — 신고당한 팀의 소명 (글 필수, 스크린샷 5장까지) */
	public record ExplainForm(String text, List<String> screenshots) {
	}

	// ─────────── 응답: GET /api/clan-wars/me ───────────

	public record ClanWarData(ClanBrief clan, List<WarTeam> teams) {
	}

	public record ClanBrief(String tag, String name) {
	}

	/**
	 * 클랜의 게임 팀 하나. leagues 는 [이름, 최소 레이팅] (프론트 상수와 같은 값, 실제 리그는 league),
	 * roster 는 [닉네임, 포지션, 티어], formats 는 [방식, 보조 설명]
	 */
	public record WarTeam(String game, String logo, String server, List<List<Object>> leagues, List<String> tiers,
			Map<String, Integer> need, List<List<String>> formats, String unit, String needNote, int rating, int rank,
			int size, Record record, String league, int placementPlayed, List<List<String>> roster,
			List<ClanWarMatch> matches, List<WarOpponent> opponents, List<WarHistory> history) {
	}

	/**
	 * 진행 중 대전 한 개 — state 는 보는 팀 기준 (INCOMING · OUTGOING · SCHEDULED · REPORT · CONFIRM · WAITING · DISPUTE).
	 * ourReport · theirReport 는 각 팀 기준 스코어, lineup 은 우리 명단 (주전 먼저, 정하지 않았으면 null).
	 * req = 답을 기다리는 일정 변경 · 취소 요청 (없으면 빠짐), noShow = 노쇼 신고로 분쟁이 된 경기면 true.
	 * 노쇼 경기만: noShowBy = 신고한 쪽 (MINE = 우리가 신고 · THEIRS = 우리가 신고당함),
	 * explainUntil = 신고당한 팀의 소명 기한, explained = 소명했는지
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ClanWarMatch(String id, String state, String kind, Boolean promo, String tag, String opp,
			int oppRating, Instant when, String format, String msg, String ourReport, String theirReport,
			@JsonInclude(JsonInclude.Include.ALWAYS) List<String> lineup, WarReq req, Boolean noShow,
			String noShowBy, Instant explainUntil, Boolean explained) {
	}

	/** 일정 변경 · 취소 요청 — type RESCHEDULE · CANCEL, by MINE · THEIRS, when = 바꾸려는 시각, note = 메시지 · 취소 사유 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record WarReq(String type, String by, Instant when, String note) {
	}

	/** 상대 후보 — 지금은 쓰지 않음 (항상 빈 배열) */
	public record WarOpponent(String tag, String name, int rating, int rank, int size, Record record, int members,
			String block) {
	}

	/** 확정된 대전 — date 는 경기 시각, score · delta 는 우리 기준, judged = 운영팀 판정으로 정해짐 */
	public record WarHistory(String res, String tag, String opp, String kind, Instant date, String score, int delta,
			boolean judged) {
	}

}
