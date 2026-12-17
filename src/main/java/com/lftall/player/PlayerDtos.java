package com.lftall.player;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.lftall.character.CharacterController.GameCharacter;
import com.lftall.common.Patch;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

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

	/**
	 * 선수 프로필 수정 요청 (#205) — PATCH /api/players/{id}, 관리자 회원 프로필 수정의 player,
	 * 대신 등록 만들기 · 고치기. 프론트는 {@code Partial<PlayerProfile>} 를 보냄.
	 * 칸이 없으면 그대로, null 이면 지움 ({@link Patch}). 글자는 앞뒤 공백을 지우고 빈 글자는 null 로 저장.
	 * PlayerProfile 의 다른 칸 (playerId · views · updatedAt · isNew · clan · discord · managed) 은 보내도 무시.
	 * 필수 값 · 게임별 규칙 (닉네임 비움 · 역할 · 캐릭터 목록 · 사진 주인 등) 은 PlayerService 가 봄
	 */
	public record PlayerPatch(
			Patch<@Size(max = 30, message = "닉네임은 30자까지입니다") String> nickname,
			Patch<@Size(max = 30, message = "realName 은 30자까지입니다") String> realName,
			Patch<@Min(value = 1900, message = "birthYear 값을 확인해 주세요")
					@Max(value = 2100, message = "birthYear 값을 확인해 주세요") Integer> birthYear,
			Patch<@Size(max = 30, message = "gameTitle 은 30자까지입니다") String> gameTitle,
			Patch<List<String>> roles,
			Patch<@Size(max = 30, message = "position 은 30자까지입니다") String> position,
			Patch<@Size(max = 100, message = "subPositions 는 100자까지입니다") String> subPositions,
			Patch<@Size(max = 30, message = "currentTier 는 30자까지입니다") String> currentTier,
			Patch<@Size(max = 10, message = "tierDivision 은 10자까지입니다") String> tierDivision,
			Patch<@Min(value = 0, message = "랭크 점수(rankPoints)는 0~9999 정수입니다")
					@Max(value = 9999, message = "랭크 점수(rankPoints)는 0~9999 정수입니다") Integer> rankPoints,
			Patch<@Size(max = 10, message = "rankServer 는 10자까지입니다") String> rankServer,
			Patch<@Size(max = 30, message = "subTiers 는 30개까지의 목록입니다") List<SubTier>> subTiers,
			Patch<@Size(max = 30, message = "staffPosition 은 30자까지입니다") String> staffPosition,
			Patch<@Size(max = 100, message = "staffCareer 는 100자까지입니다") String> staffCareer,
			Patch<@Size(max = 300, message = "staffNote 는 300자까지입니다") String> staffNote,
			Patch<@Size(max = 100, message = "picks 는 100자까지입니다") String> picks,
			Patch<List<String>> characters,   // 캐릭터 id 목록 (#163)
			Patch<@Size(max = 100, message = "peakTier 는 100자까지입니다") String> peakTier,
			Patch<String> level,              // PRO · AMATEUR
			Patch<String> region,
			Patch<@Size(max = 100, message = "career 는 100자까지입니다") String> career,
			Patch<String> bio,                // 편집기 HTML — 보이는 글자 수는 RichText 가 셈
			Patch<@Size(max = 30, message = "teamHistory 는 30개까지의 목록입니다") List<TeamHistoryEntry>> teamHistory,
			Patch<@Size(max = 30, message = "awards 는 30개까지의 목록입니다") List<PlayerAward>> awards,
			Patch<@Size(max = 30, message = "links 는 30개까지의 목록입니다") List<PlayerLink>> links,
			Patch<@Size(max = 500, message = "avatarUrl 은 500자까지입니다") String> avatarUrl,
			Patch<@Size(max = 500, message = "highlightThumbUrl 은 500자까지입니다") String> highlightThumbUrl,
			Patch<Boolean> openToOffers,
			// ↓ 대신 등록 (#126) 만 — 회원 본인 · 관리자 회원 수정에서는 무시
			Patch<@Size(max = 200, message = "contact 는 200자까지입니다") String> contact,
			Patch<@Size(max = 500, message = "permissionNote 는 500자까지입니다") String> permissionNote,
			Boolean ageConfirmed) {           // 만들 때만: 만 14세 이상 확인
	}

	/** PATCH /api/players/{id}/offers */
	public record OffersBody(Boolean openToOffers) {
	}

}
