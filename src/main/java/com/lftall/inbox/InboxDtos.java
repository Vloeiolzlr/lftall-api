package com.lftall.inbox;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 신청함 응답 — 프론트 src/lib/inbox.ts 의 InboxItem 과 같은 이름.
 * 2026-10-12 결정(#31)으로 바뀐 점 (프론트는 7단계에서):
 * - at 은 신청 시각 (UTC ISO). 화면 문구는 프론트가 만듦
 * - whoMeta · targetMeta · facts · note 대신 detail (원본 값만)
 * - war 는 내려주지 않음 (클랜대전 신청은 게시판 상대 구함으로만 생기고, 수락하면 바로 SCHEDULED)
 */
public final class InboxDtos {

	private InboxDtos() {
	}

	/**
	 * 신청 하나. box = received | sent, kind = MATCH · MERC · OFFER · JOIN.
	 * status 는 보는 쪽 기준 (보낸 쪽에는 거절도 CLOSED, 기한이 지난 대기 신청은 양쪽 다 CLOSED).
	 * who · tag · href = 상대 (클랜이면 이름 · 태그 · /clans/{id}, 선수면 닉네임 · /players/{id}).
	 * discord 는 볼 수 있을 때만 (받은 신청: 대기 · 수락 동안 신청자 것, 보낸 신청: 수락된 뒤 수락한 사람 것).
	 * target = 신청한 글 제목 (클랜 팀 가입이면 클랜 이름). recruitId 는 모집 글로 들어온 가입만
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record InboxItem(String id, String box, String kind, String status, boolean unread, Instant at,
			String who, String tag, String href, String discord, String target, String msg, String recruitId,
			Detail detail) {
	}

	/**
	 * 화면 문구를 만들 원본 값 — 신청 종류마다 있는 것만.
	 * game · server: 코드 (OW2 · VAL · LOL / KR · ASIA · NA). startsAt · format: 게시판 글의 경기 시각 · 방식.
	 * position · tier: 용병 · 가입 신청자의 포지션 · 신청 시점 티어. minTier: 용병 구함 글의 원하는 티어.
	 * league · promo · rosterSize: 팀으로 보낸 신청 (상대 구함 · 용병 제안) 의 신청 시점 리그 · 승강전 · 명단 수.
	 * interestGames: 모집 글 가입 신청의 관심 게임
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Detail(String game, String server, Instant startsAt, String format, String position, String tier,
			String minTier, String league, Boolean promo, Integer rosterSize, List<String> interestGames) {
	}

	/** GET /api/inbox/count — 답하지 않은 받은 신청 수 (헤더 배지) */
	public record InboxCount(int pending) {
	}

}
