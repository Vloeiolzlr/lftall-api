package com.lftall.site;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 배너 · 서비스 공지 (6-7, #49) 요청 · 응답 — 프론트 src/lib/admin-banners.ts · admin-notices.ts · notices.ts 와 같은 이름 · 모양.
 * 시간 (2026-10-13 결정): 배너 start · end = 한국 날짜 "YYYY-MM-DD", 공지 start · end = 한국 시각 "YYYY-MM-DDTHH:mm",
 * 둘 다 "" = 즉시 / 계속. updated · sent · updatedAt 은 ISO 8601 (BACKEND.md 10장)
 */
public final class SiteDtos {

	private SiteDtos() {
	}

	static final String DATE = "^$|^\\d{4}-\\d{2}-\\d{2}$";

	static final String DATE_TIME = "^$|^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}$";

	// ─────────── 배너 ───────────

	/**
	 * GET /api/admin/banners 한 건 (BannerMap = { hero, band, list } 각각 노출 순서대로). on = 노출 켜짐.
	 * mobileImageUrl = 640px 미만용 3:1 이미지, "" = 없음 (7-15-6, #78 — 띠 · 목록만, 히어로는 늘 "")
	 */
	public record AdminBanner(String bannerId, String name, String imageUrl, String mobileImageUrl, String alt,
			String href, boolean newTab, String start, String end, boolean on, Instant updated) {
	}

	/** PUT /api/admin/banners/{slot} 의 한 건. bannerId 가 "new-…" 처럼 없는 아이디면 새로 만듦. updated · isNew 는 무시 */
	public record BannerInput(
			@Size(max = 100, message = "배너 아이디가 너무 깁니다") String bannerId,
			@Size(max = 50, message = "배너 이름은 50자까지입니다") String name,
			@Size(max = 1000, message = "이미지 주소가 너무 깁니다") String imageUrl,
			@Size(max = 1000, message = "모바일 이미지 주소가 너무 깁니다") String mobileImageUrl,
			@Size(max = 200, message = "대체 문구는 200자까지입니다") String alt,
			@Size(max = 500, message = "링크는 500자까지입니다") String href,
			Boolean newTab,
			@Pattern(regexp = DATE, message = "시작일은 YYYY-MM-DD 형식입니다") String start,
			@Pattern(regexp = DATE, message = "종료일은 YYYY-MM-DD 형식입니다") String end,
			Boolean on) {

		/** 빠진 true/false 칸은 false (Jackson 3 는 boolean 칸이 빠지면 400 이라 Boolean 으로 받음) */
		public BannerInput {
			newTab = Boolean.TRUE.equals(newTab);
			on = Boolean.TRUE.equals(on);
		}

	}

	/** PUT /api/admin/banners/{slot} { items } — 순서 포함 슬롯 전체 */
	public record SlotBody(@NotNull(message = "items 가 필요합니다") List<@Valid @NotNull BannerInput> items) {
	}

	/** GET /api/banners?slot= 한 건 — 지금 노출 중인 것만, 노출 순서대로. mobileImageUrl "" = 없음 */
	public record PublicBanner(String bannerId, String imageUrl, String mobileImageUrl, String alt, String href,
			boolean newTab) {
	}

	// ─────────── 공지 (관리자) ───────────

	/** GET /api/admin/notices 한 건. sent = 알림을 큐에 넣은(예약이면 넣을) 시각 — 있으면 다시 보낼 수 없음 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AdminNotice(String noticeId, String kind, String title, String body, boolean pinned, String start,
			String end, String status, boolean mail, boolean dm, String audience, Instant sent, Instant updated) {
	}

	/**
	 * POST /api/admin/notices · PUT /api/admin/notices/{id} · POST …/publish 의 본문 (AdminNotice 모양).
	 * noticeId · status · sent · updated · isNew 는 무시 (아이디는 주소에서). sendNow 는 게시에서만 씀
	 */
	public record NoticeInput(
			@Pattern(regexp = "MAINT|UPDATE|POLICY|EVENT", message = "kind 는 MAINT · UPDATE · POLICY · EVENT 중 하나입니다") String kind,
			@Size(max = 100, message = "제목은 100자까지입니다") String title,
			@Size(max = 10000, message = "본문은 10000자까지입니다") String body,
			Boolean pinned,
			@Pattern(regexp = DATE_TIME, message = "시작 시각은 YYYY-MM-DDTHH:mm 형식입니다") String start,
			@Pattern(regexp = DATE_TIME, message = "끝 시각은 YYYY-MM-DDTHH:mm 형식입니다") String end,
			Boolean mail,
			Boolean dm,
			@Pattern(regexp = "ALL|PLAYER|ORG|HOST", message = "audience 는 ALL · PLAYER · ORG · HOST 중 하나입니다") String audience,
			Boolean sendNow) {

		/** 빠진 true/false 칸은 false — 임시저장(saveNoticeDraft)은 sendNow 를 안 보냄 */
		public NoticeInput {
			pinned = Boolean.TRUE.equals(pinned);
			mail = Boolean.TRUE.equals(mail);
			dm = Boolean.TRUE.equals(dm);
			sendNow = Boolean.TRUE.equals(sendNow);
		}

	}

	/** { noticeId } */
	public record NoticeId(String noticeId) {
	}

	/** GET /api/admin/notices/reach?audience= — 받는 사람 수. mail · dm = 그 채널로 받을 회원, ad = mail 중 이벤트 수신 동의 */
	public record Reach(long mail, long dm, long ad) {
	}

	// ─────────── 공지 (사용자) ───────────

	/** { k, v } — 점검 일시 · 영향 같은 요약 칸 */
	public record InfoRow(String k, String v) {
	}

	/** GET /api/notices · /api/notices/{id} · /api/notices/pinned. publishedAt = 한국 날짜, summary · info 는 없으면 빠짐 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	/** GET /api/notices/unread (#124) */
	public record NoticeUnread(int count) {
	}

	public record Notice(String noticeId, String kind, String title, String summary, String body, List<InfoRow> info,
			boolean pinned, String publishedAt, Instant updatedAt) {
	}

}
