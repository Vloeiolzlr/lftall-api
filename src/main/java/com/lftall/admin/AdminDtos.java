package com.lftall.admin;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 관리자 요청 · 응답 모양 — 프론트 src/lib/admin.ts (AdminMe) · admin-verify.ts (VerifyRequest) ·
 * admin-clans.ts (ClanApplication) 와 필드 이름을 같게
 */
public final class AdminDtos {

	private AdminDtos() {
	}

	// ─────────── 로그인 (프론트 화면은 7단계) ───────────

	public record AdminLoginBody(
			@NotBlank(message = "이메일을 입력해 주세요") @Email(message = "이메일 형식이 아닙니다") String email,
			@NotBlank(message = "비밀번호를 입력해 주세요") String password) {
	}

	/**
	 * 비밀번호가 맞으면. challenge 는 5분짜리 1회용 → POST /api/auth/admin/verify 에 코드와 함께.
	 * setup = 2단계 인증을 아직 안 만듦 → otpauthUrl 을 인증 앱에 등록(QR)한 뒤 코드 입력
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AdminChallenge(String challenge, boolean setup, String otpauthUrl) {
	}

	public record AdminVerifyBody(
			@NotBlank(message = "다시 로그인해 주세요") String challenge,
			@NotBlank(message = "인증 코드를 입력해 주세요") String code) {
	}

	// ─────────── 나 ───────────

	/** AdminMe */
	public record AdminMe(String adminId, String name, String level) {
	}

	// ─────────── 구단 인증 심사 ───────────

	public record Fact(String k, String v) {
	}

	/** VerifyDoc. url = /api/admin/uploads/{id} (관리자만, 열면 5분짜리 서명 URL 로 이동) */
	public record VerifyDoc(String docId, String type, String fileName, String ext, int pages, String sizeLabel,
			String url) {
	}

	/**
	 * VerifyRequest. 시간은 ISO UTC (BACKEND.md 10장), game · level · region 은 구단 응답처럼 한글 표기.
	 * decidedBy = "운영자 민지" / "최고관리자 준호", history = 이전 반려 요약 (재제출일 때)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record VerifyRequest(String verificationId, String orgId, String initials, String orgName, String game,
			String level, String region, Instant submittedAt, String applicantEmail, String status, Boolean resubmit,
			String history, List<Fact> facts, List<VerifyDoc> docs, String decidedBy, Instant decidedAt,
			String decisionNote) {
	}

	/** approve { memo } */
	public record MemoBody(@Size(max = 500, message = "메모는 500자까지입니다") String memo) {
	}

	/** reject { reasons, message, allowResubmit } — 사유 · 안내문은 구단 · 클랜장에게 그대로 전달 */
	public record RejectBody(
			@NotNull(message = "반려 사유를 골라 주세요") @Size(min = 1, max = 10, message = "반려 사유를 1~10개 골라 주세요") List<@NotBlank @Size(max = 50) String> reasons,
			@NotBlank(message = "보낼 안내문을 입력해 주세요") @Size(max = 2000, message = "안내문은 2000자까지입니다") String message,
			boolean allowResubmit) {
	}

	// ─────────── 클랜 심사 (6-2) ───────────

	/**
	 * ClanApplication. 타입과 다른 점 (2026-10-13 결정, #39): 시간은 ISO UTC,
	 * teams = 신청할 때 저장한 ClanTeamApplication[] 사본 그대로,
	 * decision = "운영자 민지 · 메모" / "운영자 서연 · 서버 활동 부족 · 재신청 가능"
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ClanApplication(String clanId, String tag, String name, String kind, List<Map<String, Object>> teams,
			String intro, String applicant, Instant submittedAt, String status, ClanDiscord discord,
			List<String> similar, Instant decidedAt, String decision) {
	}

	/**
	 * ClanApplication.discord. age → createdAt (ISO), msgs7d → recentActivity (봇은 7일 안에 메시지가 있었는지만 봄),
	 * inviter = "닉네임 (관리자)", checkedAt = 봇이 확인한 시각 (= 신청 시각)
	 */
	public record ClanDiscord(String name, String serverId, String inviter, int members, Instant createdAt,
			boolean recentActivity, Instant checkedAt, boolean isNew) {
	}

}
