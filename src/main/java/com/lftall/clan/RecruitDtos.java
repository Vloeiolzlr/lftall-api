package com.lftall.clan;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lftall.clan.ClanDtos.Record;

/**
 * 클랜원 모집 글 요청 · 응답 — 프론트 src/lib/clan-recruit.ts 와 같은 이름 · 모양.
 * 게임은 화면 표시값("오버워치 2"), 서버는 코드(KR), 마감일은 YYYY-MM-DD, 시각은 UTC ISO (BACKEND.md 10장)
 */
public final class RecruitDtos {

	private RecruitDtos() {
	}

	// ─────────── 요청 ───────────

	/**
	 * POST /api/clans/{clanId}/recruits · PATCH …/{recruitId} 요청 = RecruitFormValues & { status, closesAt }.
	 * status 는 DRAFT(임시저장) · OPEN(게시). close("7" · "14" · "30" · "ALWAYS")는 화면용이라 서버는 closesAt 만 봄.
	 * images = 사진 0~5장 (#114). imageUrl · imageWidth · imageHeight 는 옛 웹 화면용 — images 가 없을 때만 한 장으로 봄
	 */
	public record RecruitForm(
			String title,
			List<String> extraGames,
			List<String> activities,
			List<String> conditions,
			String body,
			String close,
			String closesAt,
			List<RecruitImage> images,
			String imageUrl,
			Integer imageWidth,
			Integer imageHeight,
			String status) {
	}

	/** 모집 글 사진 한 장 — 주소 + 원본 가로 · 세로 (px) */
	public record RecruitImage(String url, Integer width, Integer height) {
	}

	/** POST /api/recruits/{id}/join 요청 — interestGames 는 그 클랜 팀 게임 중에서 (0개도 됨), message 0~150자 */
	public record RecruitJoinForm(List<String> interestGames, String message) {
	}

	// ─────────── 응답 ───────────

	/** POST · PATCH 응답 { recruitId } */
	public record RecruitSaved(String recruitId) {
	}

	/** GET /api/clans/me/role 응답 { role } — LEADER · STAFF · MEMBER · null */
	public record MyClanRole(String role) {
	}

	/** GET /api/clans/me/brief 응답 = RecruitClanBrief (글쓰기 머리말 · 우리 클랜 게임) */
	public record RecruitClanBrief(String clanId, String tag, String name, List<BriefTeam> teams) {
	}

	public record BriefTeam(String game, String server, String league, String logo) {
	}

	/**
	 * GET /api/recruits 한 줄 = RecruitListItem. closesAt 은 상시 모집이면 null (키는 남김).
	 * managed = 운영자가 대신 올린 글 (#112, 아니면 빠짐), logoUrl = 클랜 로고 (#118, 없으면 빠짐)
	 */
	public record RecruitListItem(
			String recruitId,
			String clanId,
			String tag,
			String name,
			List<String> games,
			List<String> servers,
			List<String> extraGames,
			String title,
			List<String> activities,
			List<String> conditions,
			LocalDate closesAt,
			Instant postedAt,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean managed,
			@JsonInclude(JsonInclude.Include.NON_NULL) String logoUrl) {
	}

	/**
	 * GET /api/recruits/{id} = RecruitDetail (RecruitListItem + 상세).
	 * images = 사진 0~5장, 올린 순서 (#114, 없으면 []). 이미지 3칸은 옛 웹 화면용 첫 사진 — 없으면 빠짐. joinCount 는 owner(그 클랜 클랜장 · 운영진)일 때만.
	 * teams[].record 는 "18승 7패" 대신 { w, l } (2026-10-12 결정, BACKEND.md 10장).
	 * 운영자가 대신 올린 글(#112)만 managed · sourceUrl(클랜이 올린 원문) · externalJoinUrl("가입하러 가기" 주소),
	 * 그 클랜 팀은 league null · record 0/0. logoUrl = 클랜 로고 (#118, 없으면 빠짐)
	 */
	public record RecruitDetail(
			String recruitId,
			String clanId,
			String tag,
			String name,
			List<String> games,
			List<String> servers,
			List<String> extraGames,
			String title,
			List<String> activities,
			List<String> conditions,
			LocalDate closesAt,
			Instant postedAt,
			boolean verified,
			int members,
			String founded,
			List<DetailTeam> teams,
			String body,
			List<RecruitImage> images,
			@JsonInclude(JsonInclude.Include.NON_NULL) String imageUrl,
			@JsonInclude(JsonInclude.Include.NON_NULL) Integer imageWidth,
			@JsonInclude(JsonInclude.Include.NON_NULL) Integer imageHeight,
			long views,
			boolean owner,
			@JsonInclude(JsonInclude.Include.NON_NULL) Integer joinCount,
			boolean myRequestPending,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean managed,
			@JsonInclude(JsonInclude.Include.NON_NULL) String sourceUrl,
			@JsonInclude(JsonInclude.Include.NON_NULL) String externalJoinUrl,
			@JsonInclude(JsonInclude.Include.NON_NULL) String logoUrl) {
	}

	/** 관리자 수정 화면용 — 상세 + 허락 메모 (#112) */
	public record ManagedRecruit(RecruitDetail recruit, String permissionNote) {
	}

	public record DetailTeam(String game, String server, Record record, String league, String logo) {
	}

	/** GET /api/clans/{id}/recruits?status=ALL 한 줄 = MyRecruitRow. at = 게시 · 저장 · 마감 시각 */
	public record MyRecruitRow(
			String recruitId,
			String title,
			String status,
			LocalDate closesAt,
			int joinCount,
			long views,
			Instant at) {
	}

}
