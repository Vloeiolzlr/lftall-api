package com.lftall.notification;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.lftall.common.Codes.Game;
import com.lftall.common.Lang;
import com.lftall.notification.NotificationService.Reader;
import com.lftall.notification.NotifierRepository.RequestCtx;
import com.lftall.notification.NotifierRepository.WarTeam;

/**
 * 알림 문구 공통 도우미 (#207, 예전 Notifier 에서 분리). 알림 규칙:
 * 일이 생기면 사이트 알림 한 건씩 (2026-10-12 결정, #33). 문구는 서버가 만들고 5-2 의 DM 도 같은 문구를 씀.
 * 경기 시각은 받는 사람 시간대 + 표기 (예: 10.11(토) 20:00 KST). actor = 일을 한 사람 (그 사람에게는 안 보냄, 예약 작업은 null)
 * - 신청함: 받은 신청 → 받는 쪽 (글쓴이 / 클랜장 · 운영진 / 상대 구함 · 용병 구함 글 팀장), 수락 · 마감 · 글 수정 → 신청자
 * - 클랜대전: 확정 · 결과 먼저 입력 · 결과 확정 · 분쟁 · 일정 변경 / 취소 요청과 답 · 노쇼 신고 → 팀을 다루는 사람
 * - 지원: 새 지원자 → 구단, 합격 · 마감 · 결과 변경 → 선수
 * - 관리자 (6-1): 구단 인증 승인 · 반려 → 구단 (NOTICE). (6-2): 클랜 심사 승인 · 반려 → 클랜장 (NOTICE, 스위치 무시 DM + 이메일)
 *   (6-3): 신고 처리 → 대상 주인 (NOTICE, 스위치 무시 DM + 이메일) · 처리 / 기각 → 신고자 (REPORT)
 *   (6-4): 분쟁 판정 → 양쪽 팀 (WAR, 스위치대로)
 *   (6-5): 경고 · 정지 · 정지 해제 · 탈퇴 → 그 회원 (NOTICE, 스위치 무시 DM + 이메일, 정지 · 탈퇴 대기여도 보냄)
 *   (6-7): 서비스 공지 게시 → 대상 회원 (NOTICE, 사이트는 모두 · 이메일 / DM 은 공지에서 켠 채널만 스위치대로)
 * DM · 이메일 (5-2): 받은 신청엔 신청자 디스코드, 가입 승인엔 클랜 초대 링크, 새 지원자 이메일은 공고 연락 이메일로
 */
final class NotificationTexts {

	private NotificationTexts() {
	}

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MM.dd");
	private static final DateTimeFormatter DAY_EN = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH);
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
	/** KST · PDT 처럼 서머타임까지 반영한 약자 (약자가 없는 곳은 UTC+08:00) */
	private static final DateTimeFormatter ZONE = DateTimeFormatter.ofPattern("zzz", Locale.ENGLISH);
	static final String INBOX_CTA = "신청함에서 보기";
	static final String WAR_HREF = "/clans/war";

	/** 받을 구단 계정 — 운영자가 대신 만든 구단(#110)은 주인이 없어서 아무에게도 안 보냄 */
	static List<UUID> owner(UUID ownerUserId) {
		return ownerUserId == null ? List.of() : List.of(ownerUserId);
	}

	static String inbox(RequestCtx r) {
		return "/inbox?id=" + r.id();
	}

	/** 10.11(토) 20:00 KST — 받는 사람 시간대 */
	static String when(Instant at, ZoneId zone) {
		if (at == null) {
			return null;
		}
		var t = at.atZone(zone);
		return t.format(DAY) + "(" + t.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.KOREAN) + ") "
				+ t.format(TIME) + " " + t.format(ZONE).replace("GMT", "UTC");
	}

	/** 10.11(토) 20:00 KST · 영어는 Oct 11 (Sat) 20:00 KST — 받는 사람 시간대 · 언어 */
	static String when(Instant at, Reader r) {
		if (at == null || r.lang() == Lang.KO) {
			return when(at, r.zone());
		}
		var t = at.atZone(r.zone());
		return t.format(DAY_EN) + " (" + t.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + ") "
				+ t.format(TIME) + " " + t.format(ZONE).replace("GMT", "UTC");
	}

	/** 영어 문구의 제목 따옴표 — “제목” */
	static String q(String title) {
		return "\u201C" + title + "\u201D";
	}

	/** 우리 기준 점수 + 승패 — "우리 기준 3 : 2 승" · "Your side 3 : 2 · Win" */
	static String score(String ours, Lang l) {
		return l == Lang.EN ? "Your side " + ours + (wins(ours) ? " · Win" : " · Loss")
				: "우리 기준 " + ours + (wins(ours) ? " 승" : " 패");
	}

	/** 레이팅 변화 — "레이팅 +12" · "Rating +12" (리그전이 아니면 null) */
	static String delta(WarTeam t, Lang l) {
		return t.delta() == null ? null : l.pick("레이팅 ", "Rating ") + (t.delta() >= 0 ? "+" : "") + t.delta();
	}

	static String clan(WarTeam t) {
		return clan(t.tag(), t.clanName());
	}

	static String clan(String tag, String name) {
		return tag == null ? Objects.requireNonNullElse(name, "") : "[" + tag + "] " + name;
	}

	/** 이름 + 이/가 */
	static String subject(String name) {
		return name + (batchim(name) ? "이" : "가");
	}

	/** 이름 + 와/과 */
	static String with(String name) {
		return name + (batchim(name) ? "과" : "와");
	}

	/** 마지막 글자가 받침 있는 한글인지 (영문 · 숫자는 받침 없음으로 봄) */
	static boolean batchim(String s) {
		if (s == null || s.isEmpty()) {
			return false;
		}
		char c = s.charAt(s.length() - 1);
		return c >= 0xAC00 && c <= 0xD7A3 && (c - 0xAC00) % 28 != 0;
	}

	/** null · 빈 값을 빼고 " · " 로 이음 (다 비면 null) */
	static String join(String... parts) {
		String s = Stream.of(parts).filter(p -> p != null && !p.isBlank()).collect(Collectors.joining(" · "));
		return s.isEmpty() ? null : s;
	}

	static String gameLabel(String code) {
		try {
			return Game.valueOf(code).label();
		}
		catch (RuntimeException e) {
			return Objects.requireNonNullElse(code, "");
		}
	}

	/** "3 : 2" → "2 : 3" */
	static String flip(String score) {
		String[] p = score.split(" : ");
		return p.length == 2 ? p[1] + " : " + p[0] : score;
	}

	static boolean wins(String score) {
		String[] p = score.split(" : ");
		return p.length == 2 && Integer.parseInt(p[0].trim()) > Integer.parseInt(p[1].trim());
	}

}
