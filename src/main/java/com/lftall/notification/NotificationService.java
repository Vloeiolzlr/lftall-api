package com.lftall.notification;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.error.ApiException;
import com.lftall.notification.DeliveryService.Extras;
import com.lftall.notification.NotificationDtos.AccountSettings;
import com.lftall.notification.NotificationDtos.LocaleForm;
import com.lftall.notification.NotificationDtos.AlertForm;
import com.lftall.notification.NotificationDtos.AlertPref;
import com.lftall.notification.NotificationDtos.AppNotification;
import com.lftall.notification.NotificationDtos.DiscordLink;
import com.lftall.notification.NotificationRepository.AccountRow;
import com.lftall.notification.NotificationRepository.NewNotification;

/**
 * 사이트 알림 · 알림 스위치 (2026-10-12 결정, #33)
 * - 알림은 일이 생긴 트랜잭션 안에서 쌓음 (일이 되돌려지면 알림도 없음). 일을 한 사람 본인에게는 안 보냄
 * - 목록: 최신순 50개, ?cursor=마지막 알림 id 로 다음, 90일 지난 건 안 보임. 안 읽은 수 API 는 없음 (프론트가 셈)
 * - 읽음: 남의 알림 · 없는 알림 404, 이미 읽은 건 그냥 성공
 * - 스위치: 줄이 없으면 프론트 목업과 같은 기본값. 구단은 POSTING · NOTICE · REPORT 만 (다른 종류는 400)
 * - DM · 이메일: 알림과 같은 트랜잭션에서 발송 대기표에 넣음 → DeliveryJob 이 보냄 (5-2, #35)
 */
@Service
public class NotificationService {

	static final int PAGE = 50;

	/** 알림 문구 — 제목 · 본문(없으면 null) */
	public record Msg(String title, String body) {
	}

	/** 역할별 스위치 기본값 — 이메일은 전부 꺼짐 (8-6), 회원이 켜야 감 */
	static final Map<String, Map<String, AlertPref>> DEFAULTS = Map.of(
			"PLAYER", ordered(
					NotificationDtos.APPLY, new AlertPref(false, true),
					NotificationDtos.RESULT, new AlertPref(false, true),
					NotificationDtos.WAR, new AlertPref(false, true),
					NotificationDtos.POSTING, new AlertPref(false, true),
					NotificationDtos.NOTICE, new AlertPref(false, false),
					NotificationDtos.REPORT, new AlertPref(false, false)),
			"ORG", ordered(
					NotificationDtos.POSTING, new AlertPref(false, true),
					NotificationDtos.NOTICE, new AlertPref(false, false),
					NotificationDtos.REPORT, new AlertPref(false, false)),
			// 주최자 (#142) — 대회 알림 스위치는 대회 게시판 이슈에서 추가
			"HOST", ordered(
					NotificationDtos.NOTICE, new AlertPref(false, false),
					NotificationDtos.REPORT, new AlertPref(false, false)));

	private final NotificationRepository notifications;
	private final DeliveryService deliveries;

	public NotificationService(NotificationRepository notifications, DeliveryService deliveries) {
		this.notifications = notifications;
		this.deliveries = deliveries;
	}

	// ─────────── 쌓기 (다른 서비스가 부름) ───────────

	/**
	 * 알림 쌓기 — 받는 사람마다 그 사람 시간대로 문구를 만듦 (text). actor(일을 한 사람)와 겹친 사람은 빼고 한 번씩만.
	 * 부르는 쪽 트랜잭션에 함께 들어감
	 */
	@Transactional
	public void send(Collection<UUID> to, UUID actor, String kind, String href, String cta,
			Function<ZoneId, Msg> text) {
		send(to, actor, kind, href, cta, text, Extras.NONE);
	}

	/** extras: DM · 이메일에만 덧붙일 것 (신청자 디스코드 · 클랜 초대 링크 · 공고 연락 이메일) */
	@Transactional
	public void send(Collection<UUID> to, UUID actor, String kind, String href, String cta,
			Function<ZoneId, Msg> text, Extras extras) {
		var users = new LinkedHashSet<UUID>(to);
		users.remove(null);
		users.remove(actor);
		if (users.isEmpty()) {
			return;
		}
		Map<UUID, ZoneId> zones = notifications.zones(users);
		var cache = new LinkedHashMap<ZoneId, Msg>();
		var rows = new ArrayList<NewNotification>();
		for (UUID u : users) {
			Msg m = cache.computeIfAbsent(zones.getOrDefault(u, NotificationRepository.zone(null)), text);
			rows.add(new NewNotification(u, kind, m.title(), m.body(), href, cta));
		}
		deliveries.enqueue(kind, notifications.insert(rows), extras);
	}

	// ─────────── 목록 · 읽음 ───────────

	/** GET /api/notifications?cursor= */
	@Transactional(readOnly = true)
	public List<AppNotification> list(AuthSession viewer, String cursor) {
		UUID me = requireLogin(viewer);
		UUID after = cursor == null || cursor.isBlank() ? null : uuidOr400(cursor);
		if (after != null && !notifications.exists(me, after)) {
			throw invalid("cursor 는 받은 알림 id 여야 합니다");
		}
		return notifications.page(me, after, PAGE);
	}

	/** POST /api/notifications/{id}/read */
	@Transactional
	public void read(String id, AuthSession viewer) {
		UUID me = requireLogin(viewer);
		UUID nid = uuidOr404(id);
		if (notifications.markRead(me, nid) == 0 && !notifications.exists(me, nid)) {
			throw ApiException.notFound();
		}
	}

	/** POST /api/notifications/read-all */
	@Transactional
	public void readAll(AuthSession viewer) {
		notifications.markAllRead(requireLogin(viewer));
	}

	// ─────────── 설정 ───────────

	/** GET /api/me/settings — 관리자는 404 (관리자 단계에서) */
	@Transactional(readOnly = true)
	public AccountSettings settings(AuthSession viewer) {
		UUID me = requireLogin(viewer);
		AccountRow a = notifications.account(me).orElseThrow(ApiException::notFound);
		Map<String, AlertPref> defaults = DEFAULTS.get(a.role());
		if (defaults == null) {
			throw ApiException.notFound();
		}
		String loginMethod = a.hasPassword() ? "EMAIL" : a.google() ? "GOOGLE" : "DISCORD";
		String roleLabel = switch (a.role()) {
			case "ORG" -> a.orgName() == null ? "구단" : "구단 (" + a.orgName() + " 관리자)";
			case "HOST" -> "주최자";
			default -> "선수";
		};
		DiscordLink discord = a.discordHandle() == null && a.discordLinkedAt() == null
				? new DiscordLink(false, null, null, null)
				: new DiscordLink(true, a.discordName(), a.discordHandle(), a.discordLinkedAt() == null ? null
						: a.discordLinkedAt().atZone(NotificationRepository.zone(a.zone())).toLocalDate().toString());
		return new AccountSettings(a.role(), loginMethod, a.email(), roleLabel, discord, alerts(me, a.role()), a.locale());
	}

	/** PATCH /api/me/settings/locale { locale } (#161) — 웹이 언어 버튼 · 설정에서 부름. 이미 받은 알림은 그대로 */
	@Transactional
	public void updateLocale(AuthSession viewer, LocaleForm f) {
		UUID me = requireLogin(viewer);
		if (f == null || f.locale() == null || !f.locale().matches(com.lftall.common.Lang.PATTERN)) {
			throw invalid("locale 은 ko · en 중 하나입니다");
		}
		notifications.saveLocale(me, f.locale());
	}

	/** PATCH /api/me/settings/alerts { alertId, channel, on } */
	@Transactional
	public void updateAlert(AuthSession viewer, AlertForm f) {
		UUID me = requireLogin(viewer);
		Map<String, AlertPref> defaults = DEFAULTS.get(viewer.role().name());
		if (defaults == null) {
			throw ApiException.notFound();
		}
		if (f == null || f.on() == null) {
			throw invalid("alertId · channel · on 을 보내 주세요");
		}
		AlertPref def = defaults.get(f.alertId());
		if (def == null) {
			throw invalid("alertId 는 " + String.join(" · ", defaults.keySet()) + " 중 하나입니다");
		}
		if (!"email".equals(f.channel()) && !"dm".equals(f.channel())) {
			throw invalid("channel 은 email · dm 중 하나입니다");
		}
		notifications.savePref(me, f.alertId(), def, f.channel(), f.on());
	}

	/** 역할별 기본값 (관리자 등 없는 역할은 빈 값) — 디스코드 해제가 씀 */
	public static Map<String, AlertPref> defaults(String role) {
		return DEFAULTS.getOrDefault(role, Map.of());
	}

	/** 이 회원의 종류별 스위치 (기본값 + 저장한 값) */
	public Map<String, AlertPref> alerts(UUID userId, String role) {
		Map<String, AlertPref> saved = notifications.prefs(userId);
		var out = new LinkedHashMap<String, AlertPref>();
		DEFAULTS.getOrDefault(role, Map.of()).forEach((k, v) -> out.put(k, saved.getOrDefault(k, v)));
		return out;
	}

	/** 여러 회원의 종류별 스위치 (기본값 + 저장한 값) — 회원 id → 역할 (관리자 회원 상세) */
	public Map<UUID, Map<String, AlertPref>> alerts(Map<UUID, String> roles) {
		Map<UUID, Map<String, AlertPref>> saved = notifications.prefs(roles.keySet());
		var out = new java.util.HashMap<UUID, Map<String, AlertPref>>();
		roles.forEach((id, role) -> {
			Map<String, AlertPref> mine = saved.getOrDefault(id, Map.of());
			var m = new LinkedHashMap<String, AlertPref>();
			DEFAULTS.getOrDefault(role, Map.of()).forEach((k, v) -> m.put(k, mine.getOrDefault(k, v)));
			out.put(id, m);
		});
		return out;
	}

	// ─────────── 안쪽 ───────────

	private static Map<String, AlertPref> ordered(Object... kv) {
		var m = new LinkedHashMap<String, AlertPref>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], (AlertPref) kv[i + 1]);
		}
		return m;
	}

	private static UUID requireLogin(AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		return viewer.userId();
	}

	private static UUID uuidOr404(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
	}

	private static UUID uuidOr400(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw invalid("cursor 는 받은 알림 id 여야 합니다");
		}
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
