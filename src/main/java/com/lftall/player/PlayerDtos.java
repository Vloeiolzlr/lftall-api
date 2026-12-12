package com.lftall.player;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.lftall.character.CharacterController.GameCharacter;

/** 선수 프로필 응답 · 요청 모양 — 프론트 src/lib/types.ts 의 PlayerProfile 과 필드 이름 · 선택 여부를 같게 */
public final class PlayerDtos {

	private PlayerDtos() {
	}

	/**
	 * PlayerProfile. 비어 있는 선택 필드는 빼고 내려감 (NON_NULL).
	 * discord 는 권한이 없으면 아예 빠짐 (BACKEND.md 4장).
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record PlayerProfile(
			String playerId,
			String nickname,
			String realName,
			Integer birthYear,
			String gameTitle,          // "오버워치 2" — 가입 때 안 골랐으면 없음
			List<String> roles,        // PLAYER · STAFF
			String position,
			String subPositions,
			String currentTier,
			String tierDivision,
			Integer rankPoints,        // 발로란트 불멸 · 레디언트 RR, 롤 마스터 이상 LP (#187) — 없으면 빠짐
			String rankServer,         // KR · AP · OTHER (#187) — 오버워치 · 미입력은 빠짐
			List<SubTier> subTiers,
			String staffPosition,
			String staffCareer,
			String staffNote,
			String picks,             // 예전 표시용 "키리코 · 아나" — 웹이 characters 로 바뀌면 뺌 (#163)
			List<GameCharacter> characters, // 주요 요원 · 영웅 · 챔피언 (#163, 최대 3개, 없으면 [])
			String peakTier,
			String level,              // PRO · AMATEUR
			String region,             // "한국"
			String career,
			String bio,
			List<TeamHistoryEntry> teamHistory,
			List<PlayerAward> awards,
			List<PlayerLink> links,
			String avatarUrl,
			String highlightThumbUrl,
			boolean openToOffers,
			String discord,
			long views,
			Instant updatedAt,
			@JsonProperty("isNew") Boolean isNew,   // 한 번도 저장 안 했으면 true, 아니면 빠짐
			Clan clan,                             // 소속 클랜 배지 (인증 클랜만, 없으면 빠짐)
			Boolean managed,                       // 운영자가 대신 등록 (#126) 이면 true, 아니면 빠짐
			String contact) {                      // managed 만: 연락 링크 · 아이디 (로그인한 사람에게만)
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record SubTier(String position, String tier, String division) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record TeamHistoryEntry(String teamName, String period, String role, String note, Boolean current) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record PlayerAward(String year, String event, String team, String result, Boolean highlight) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record PlayerLink(String kind, String label, String url) {
	}

	public record Clan(String clanId, String tag, String name, String role) {
	}

	/**
	 * GET /api/players 목록 한 줄 — 프론트 PlayerSummary. 선수 · 스태프를 둘 다 고른 사람은 kind 별로 한 줄씩.
	 * STAFF 줄: position = 스태프 직무, tier · career = 스태프 경력, picks = 주요 업무(staffNote),
	 * avatarUrl = 프로필 사진 (없으면 빠짐 — 화면은 게임 로고)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record PlayerSummary(
			String playerId,
			String nickname,
			String kind,               // PLAYER · STAFF
			String level,
			String gameTitle,
			String position,
			String subPositions,       // 가능 포지션 "감시자 · 전략가" (#128) — 선수 줄만, 없으면 빠짐
			String tier,
			Integer rankPoints,        // #187 선수 줄만, 없으면 빠짐
			String rankServer,         // #187 선수 줄만, 없으면 빠짐
			String region,
			String career,
			String picks,              // 비어 있으면 빠짐. 선수 줄은 예전 표시용 "키리코 · 아나" (#163)
			List<GameCharacter> characters, // 선수 줄만 (#163), 스태프 줄은 빠짐
			boolean openToOffers,
			String avatarUrl,          // 없으면 빠짐
			Boolean managed) {         // 운영자가 대신 등록 (#126) 이면 true, 아니면 빠짐
	}

	/**
	 * GET /api/admin/managed-players 한 건 (#126) = 프로필(본인이 보는 모양, managed · contact 포함) + 허락 메모 + 만든 시각.
	 * 요청은 PlayerProfile 과 같은 키 + contact · permissionNote (+ 만들 때 ageConfirmed)
	 */
	public record ManagedPlayer(PlayerProfile player, String permissionNote, Instant createdAt) {
	}

	/** PATCH /api/players/{id}/offers */
	public record OffersBody(Boolean openToOffers) {
	}

}
