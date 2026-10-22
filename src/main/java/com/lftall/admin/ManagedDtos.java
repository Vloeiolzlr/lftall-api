package com.lftall.admin;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lftall.org.OrgDtos.OrgProfile;
import com.lftall.posting.PostingDtos.PostingForm;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 미가입 팀 공고 대신 올리기 (#110) 요청 · 응답. 구단 폼은 org.OrgDtos.OrgForm, 공고 폼은 posting.PostingDtos.PostingForm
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

}
