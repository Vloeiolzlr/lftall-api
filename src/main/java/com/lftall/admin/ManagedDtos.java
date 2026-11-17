package com.lftall.admin;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lftall.clan.ClanDtos.ClanProfile;
import com.lftall.clan.RecruitDtos.RecruitForm;
import com.lftall.org.OrgDtos.OrgProfile;
import com.lftall.posting.PostingDtos.PostingForm;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 미가입 팀 공고 대신 올리기 (#110) · 미가입 클랜 모집 글 대신 올리기 (#112) · 선수 대신 등록 (#126) 요청 · 응답. 구단 폼은 org.OrgDtos.OrgForm, 공고 폼은 posting.PostingDtos.PostingForm
 * 그대로 쓰고, 대신 올린 공고 칸(지원 링크 · 원문 링크 · 허락 메모)만 바깥에 둠. 시각은 ISO 8601 (BACKEND.md 10장)
 */
public final class ManagedDtos {

	private ManagedDtos() {
	}

	/**
	 * GET /api/admin/managed-orgs 한 건 = 구단 프로필(OrgProfile, managed: true) + 그 구단 공고.
	 * 공고 status = OPEN · CLOSED · HIDDEN (숨김이 먼저)
	 */
	public record ManagedOrg(OrgProfile org, List<ManagedPostingRow> postings) {
	}

	/** 대신 올린 공고 한 줄 — 관리자 목록용 (허락 메모 포함) */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ManagedPostingRow(String postingId, String title, String status, String externalApplyUrl,
			String sourceUrl, String permissionNote, Instant createdAt) {
	}

	/**
	 * POST /api/admin/managed-orgs/{id}/postings · PATCH /api/admin/managed-postings/{id} 요청.
	 * posting = 구단 공고 폼과 같은 값 (연락처는 없어도 됨), externalApplyUrl = "지원하러 가기" 주소 (https · mailto, 필수),
	 * sourceUrl = 팀이 올린 원문 (https, 선택), permissionNote = 허락받은 곳 · 날짜 (필수, 관리자만 봄)
	 */
	public record ManagedPostingBody(PostingForm posting, String externalApplyUrl, String sourceUrl,
			String permissionNote) {
	}

	/** POST /api/admin/managed-orgs/{id}/handover — email = 넘겨받을 구단 계정 이메일, memo = 요청 경로 등 (선택) */
	public record HandoverBody(
			@NotBlank(message = "넘겨받을 구단 계정 이메일을 입력해 주세요") @Email(message = "이메일 형식이 아닙니다")
			@Size(max = 254, message = "이메일은 254자까지입니다") String email,
			@Size(max = 500, message = "메모는 500자까지입니다") String memo) {
	}

	/** 넘겨주기 응답 — orgId = 넘겨받은 구단, moved = 옮긴 공고 수 */
	public record HandedOver(String orgId, int moved) {
	}

	// ─────────── 클랜 (#112) ───────────

	/**
	 * GET /api/admin/managed-clans 한 건 = 클랜 프로필(ClanProfile, managed: true) + 그 클랜 모집 글.
	 * 클랜 폼은 clan.ClanDtos.ManagedClanForm
	 */
	public record ManagedClan(ClanProfile clan, List<ManagedRecruitRow> recruits) {
	}

	/** 대신 올린 모집 글 한 줄 — status = DRAFT · OPEN · CLOSED · HIDDEN (숨김이 먼저), closesAt 은 상시면 null */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ManagedRecruitRow(String recruitId, String title, String status, LocalDate closesAt,
			String sourceUrl, String permissionNote, Instant createdAt) {
	}

	/**
	 * POST /api/admin/managed-clans/{id}/recruits · PATCH /api/admin/managed-recruits/{id} 요청.
	 * recruit = 클랜 모집 글 폼과 같은 값 (status DRAFT · OPEN, closesAt 비우면 상시), sourceUrl = 클랜이 올린 원문 (https, 선택),
	 * permissionNote = 허락받은 곳 · 날짜 (필수, 관리자만 봄)
	 */
	public record ManagedRecruitBody(RecruitForm recruit, String sourceUrl, String permissionNote) {
	}

	/**
	 * POST /api/admin/managed-clans/{id}/handover — clanTag = 넘겨받을 클랜의 태그 (가입 · 승인된 일반 클랜),
	 * memo = 요청 경로 등 (선택)
	 */
	public record ClanHandoverBody(
			@NotBlank(message = "넘겨받을 클랜 태그를 입력해 주세요")
			@Size(max = 5, message = "태그는 5자까지입니다") String clanTag,
			@Size(max = 500, message = "메모는 500자까지입니다") String memo) {
	}

	/** 클랜 넘겨주기 응답 — clanId = 넘겨받은 클랜, moved = 옮긴 모집 글 수, closed = 그 클랜에 게시 중 글이 있어서 마감으로 옮긴 수 */
	public record ClanHandedOver(String clanId, int moved, int closed) {
	}

	// ─────────── 선수 (#126) ───────────
	// 목록 · 상세 = player.PlayerDtos.ManagedPlayer, 만들기 · 고치기 요청 = PlayerProfile 과 같은 키 (Map)

	/**
	 * POST /api/admin/managed-players/{id}/handover — email = 넘겨받을 선수 계정 이메일, memo = 요청 경로 등 (선택),
	 * overwrite = 그 회원이 이미 저장한 프로필을 지우고 덮어쓰기 (선택, 기본 false · #138)
	 */
	public record PlayerHandoverBody(
			@NotBlank(message = "넘겨받을 선수 계정 이메일을 입력해 주세요") @Email(message = "이메일 형식이 아닙니다")
			@Size(max = 254, message = "이메일은 254자까지입니다") String email,
			@Size(max = 500, message = "메모는 500자까지입니다") String memo,
			Boolean overwrite) {
	}

	/** 선수 넘겨주기 응답 — playerId 는 그대로 (주소가 안 바뀜) */
	public record PlayerHandedOver(String playerId) {
	}

}
