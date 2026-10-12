package com.lftall.player;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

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
			List<SubTier> subTiers,
			String staffPosition,
			String staffCareer,
			String staffNote,
			String picks,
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
			Clan clan) {                           // 소속 클랜 배지 (인증 클랜만, 없으면 빠짐)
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

	/** PATCH /api/players/{id}/offers */
	public record OffersBody(Boolean openToOffers) {
	}

}
