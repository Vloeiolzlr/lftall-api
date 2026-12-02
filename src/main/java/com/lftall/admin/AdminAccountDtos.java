package com.lftall.admin;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 6-8 관리자 계정 · 처리 기록 · 대시보드 요청 · 응답 모양 — 프론트 src/lib/admin-admins.ts (AdminAccount) ·
 * admin-audit.ts (AuditEntry) · admin.ts (AdminDashboard) 와 필드 이름을 같게.
 * 타입과 다른 점 (2026-10-13 결정, #51): 시간은 ISO UTC, reportQueue 에 firstAt 추가
 */
public final class AdminAccountDtos {

	private AdminAccountDtos() {
	}

	// ─────────── 관리자 계정 (SUPER 만) ───────────

	/**
	 * AdminAccount. lastLocation = 마지막 로그인 IP 를 가린 값 ("211.234.*.*"),
	 * invite 는 초대 중(INVITED)만, disabled 는 비활성(DISABLED)만. by = "최고관리자 준호"
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AdminAccount(String adminId, String name, String email, String level, String status,
			Instant joinedAt, Instant lastLoginAt, String lastLocation, boolean twoFactor, Invite invite,
			Disabled disabled) {
	}

	public record Invite(Instant at, String by, Instant expires) {
	}

	public record Disabled(Instant at, String by, String reason) {
	}

	/** POST /api/admin/admins/invite */
	public record InviteBody(
			@NotBlank(message = "이름을 입력해 주세요") @Size(max = 20, message = "이름은 20자까지입니다") String name,
			@NotBlank(message = "이메일을 입력해 주세요") @Email(message = "이메일 형식을 확인해 주세요") @Size(max = 254) String email,
			@NotBlank(message = "등급을 골라 주세요") @Pattern(regexp = "SUPER|OPERATOR", message = "등급은 SUPER · OPERATOR 중 하나입니다") String level) {
	}

	public record AdminId(String adminId) {
	}

	/** PATCH /api/admin/admins/{id} { level } */
	public record LevelBody(
			@NotBlank(message = "등급을 골라 주세요") @Pattern(regexp = "SUPER|OPERATOR", message = "등급은 SUPER · OPERATOR 중 하나입니다") String level) {
	}

	/** PATCH /api/admin/me { name } — 6-1 약속 (관리자 이름 수정) */
	public record NameBody(
			@NotBlank(message = "이름을 입력해 주세요") @Size(max = 20, message = "이름은 20자까지입니다") String name) {
	}

	// ─────────── 초대 수락 (API.md 에 없던 주소, 2026-10-13 결정 #51) ───────────

	/** GET /api/auth/admin/invite?token= */
	public record InviteInfo(String name, String email, String level, Instant expiresAt) {
	}

	/** POST /api/auth/admin/invite/accept — 2단계 인증은 수락 뒤 첫 관리자 로그인에서 등록 */
	public record AcceptBody(
			@NotBlank(message = "초대 링크를 다시 열어 주세요") @Size(max = 100, message = "초대 링크를 다시 열어 주세요") String token,
			@NotBlank(message = "비밀번호를 입력해 주세요") @Size(min = 8, max = 72, message = "비밀번호는 8~72자입니다") String password) {
	}

	// ─────────── 처리 기록 (SUPER 만) ───────────

	/** AuditEntry. at = ISO UTC, ip = 가린 값, link 는 바로가기가 있을 때만 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AuditEntry(String id, Instant at, String actor, String action, String tone, String target,
			String note, String ip, String link) {
	}

	// ─────────── 대시보드 ───────────

	/** AdminDashboard. today = 한국 날짜 "2026-10-05", series 는 30일 (마지막이 오늘) */
	public record AdminDashboard(String today, List<Todo> todos, Map<String, List<Long>> series,
			ActivePostings activePostings, List<VerifyItem> verifyQueue, List<ReportItem> reportQueue,
			List<RecentAudit> audit) {
	}

	/** key = verify · reports · tournaments · members, flag 는 0이면 뺌 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Todo(String key, String label, long value, String flag, String note, String cta) {
	}

	public record ActivePostings(long value, long deltaPct) {
	}

	public record VerifyItem(String orgId, String initials, String name, String meta, long ageDays) {
	}

	/** meta = "신고 3", firstAt = 첫 신고 시각 (타입에 추가) */
	public record ReportItem(String reportId, String kind, String reason, boolean urgent, String meta, String target,
			Instant firstAt) {
	}

	public record RecentAudit(String id, Instant time, String actor, String action, String tone, String target,
			String note) {
	}

	/** GET /api/admin/counts — 관리자 사이드바 배지 (BACKEND.md 6장). tournaments = 대회 승인 대기 + 수정됨 + 열린 제보 (#146 · #150) */
	public record AdminCounts(long verify, long clans, long disputes, long reports, long tournaments) {
	}

	// ─────────── 공통 ───────────

	/**
	 * 접속 IP 가리기 — IPv4 는 앞 두 칸 ("211.234.*.*"), IPv6 는 앞 두 묶음 ("2001:db8:*").
	 * IPv6 는 줄여 쓴 모양("::1")과 풀어 쓴 모양("0:0:0:0:0:0:0:1")이 같게 나오도록 먼저 풀고,
	 * IPv4 를 담은 IPv6 ("::ffff:1.2.3.4")는 IPv4 로. 처리 기록 · CSV · 관리자 계정 목록 모두 이 값만 내보냄 (DB 에는 원래 값)
	 */
	public static String maskIp(String ip) {
		if (ip == null || ip.isBlank()) {
			return "";
		}
		String v = ip.strip();
		int slash = v.indexOf('/'); // inet 이 "1.2.3.4/32" 로 올 때
		if (slash > 0) {
			v = v.substring(0, slash);
		}
		if (!v.matches("[0-9A-Fa-f:.%]+")) { // 숫자 주소만 (이름을 넘기면 DNS 조회가 일어나므로)
			return "*";
		}
		byte[] b;
		try {
			b = java.net.InetAddress.getByName(v.split("%")[0]).getAddress();
		}
		catch (java.net.UnknownHostException e) {
			return "*";
		}
		if (b.length == 4) {
			return (b[0] & 0xff) + "." + (b[1] & 0xff) + ".*.*";
		}
		return Integer.toHexString(((b[0] & 0xff) << 8) | (b[1] & 0xff)) + ":"
				+ Integer.toHexString(((b[2] & 0xff) << 8) | (b[3] & 0xff)) + ":*";
	}

}
