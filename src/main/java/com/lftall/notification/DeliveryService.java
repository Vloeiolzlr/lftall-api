package com.lftall.notification;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

import com.lftall.common.Lang;
import com.lftall.common.mail.Mailer;
import com.lftall.common.mail.Mailer.Mail;
import com.lftall.discord.DiscordClient;
import com.lftall.discord.DiscordClient.Button;
import com.lftall.discord.DiscordClient.Dm;
import com.lftall.discord.DiscordClient.DiscordException;
import com.lftall.notification.DeliveryRepository.Content;
import com.lftall.notification.DeliveryRepository.Due;
import com.lftall.notification.DeliveryRepository.Recipient;
import com.lftall.notification.NotificationDtos.AlertPref;

/**
 * 사이트 알림을 디스코드 DM · 이메일로도 보내기 (2026-10-12 결정, #35)
 * - 쌓기: 알림과 같은 트랜잭션에서 종류별 스위치를 보고 발송 대기표에 넣음. 이메일은 이메일 스위치가 켜졌을 때만 (8-6: 디스코드 미연결 · DM 실패 때 이메일로 대신 보내기 없앰).
 *   Extras.ALWAYS 면 스위치를 안 보고 DM + 이메일 (클랜 심사 결과, #39)
 * - 보내기: 예약 작업이 10초마다. 실패하면 1분 · 5분 · 30분 뒤 다시 (총 4번). DM 이 막혔으면(디스코드 4xx) 바로 FAILED
 * - 하나라도 실제로 보내면 그 알림 dm = true. 문구는 사이트 알림과 같음 + "확인하기" 링크
 * - DM 모양 (7-16, #81): 제목 한 줄 + 알림 종류별 색 띠 박스 + 링크 버튼 (확인하기 · 클랜 디스코드 참가)
 * - 활동 중(ACTIVE)이 아닌 회원 · 관리자에게는 안 보냄. 단 Extras.ALWAYS(관리자 안내)는 정지 · 탈퇴 대기 회원에게도 보냄 —
 *   보낼 때 이메일은 활동 중인 회원만 찾으므로 쌓을 때 로그인 이메일을 적어 둠 (#45)
 */
@Service
public class DeliveryService {

	private static final Logger log = LoggerFactory.getLogger(DeliveryService.class);

	/** DM 박스 왼쪽 색 띠 — 알림 종류별 (7-16) */
	static final Map<String, Integer> COLORS = Map.of(
			NotificationDtos.APPLY, 0x22D3EE, // 청록 (사이트 강조색)
			NotificationDtos.RESULT, 0x22C55E, // 초록
			NotificationDtos.WAR, 0xF97316, // 주황
			NotificationDtos.POSTING, 0x3B82F6, // 파랑
			NotificationDtos.NOTICE, 0x9CA3AF, // 회색
			NotificationDtos.REPORT, 0xEF4444); // 빨강

	static final String DM_FOOTER = "LFTALL · 알림 설정에서 끌 수 있어요";
	static final String DM_FOOTER_EN = "LFTALL · You can turn these off in notification settings";
	/** 받은 신청 DM 에 붙는 신청자 디스코드 줄 (Notifier) — 영어 회원에게는 앞말만 바꿈 */
	static final String APPLICANT_DISCORD = "신청자 디스코드: ";

	static final int MAX_ATTEMPTS = 4;
	/** 안 보낸 이유 (notification_deliveries.reason, V45) */
	static final String SWITCH_OFF = "SWITCH_OFF", NO_DISCORD = "NO_DISCORD", INACTIVE = "INACTIVE",
			NO_EMAIL = "NO_EMAIL";
	static final int BATCH = 50;

	/**
	 * 알림과 함께 넘기는 것. emailTo = 회원 이메일 대신 보낼 곳, note = DM · 이메일에 덧붙일 줄, invite = DM 에 클랜 서버 초대 링크,
	 * email · dm = 이 채널을 써도 되는지 (서비스 공지는 관리자가 고른 채널만, #49)
	 */
	public record Extras(String emailTo, String note, String inviteServerId, String inviteFallback, boolean always,
			boolean email, boolean dm) {

		public static final Extras NONE = new Extras(null, null, null, null);

		/** 스위치와 상관없이 DM(디스코드 연결 시) + 이메일 — 한 번뿐인 중요한 결과 (클랜 심사, #39) */
		public static final Extras ALWAYS = new Extras(null, null, null, null, true);

		public Extras(String emailTo, String note, String inviteServerId, String inviteFallback) {
			this(emailTo, note, inviteServerId, inviteFallback, false);
		}

		public Extras(String emailTo, String note, String inviteServerId, String inviteFallback, boolean always) {
			this(emailTo, note, inviteServerId, inviteFallback, always, true, true);
		}

		/** 회원 스위치대로 보내되 이 채널만 (둘 다 false 면 사이트 알림만) */
		public static Extras only(boolean email, boolean dm) {
			return new Extras(null, null, null, null, false, email, dm);
		}

	}

	/** 알림 한 건 = 받는 사람 한 명 */
	public record Created(UUID notificationId, Instant createdAt, UUID userId) {
	}

	private final DeliveryRepository deliveries;
	private final NotificationRepository notifications;
	private final DiscordClient discord;
	private final Mailer mailer;
	private final String webUrl;

	public DeliveryService(DeliveryRepository deliveries, NotificationRepository notifications, DiscordClient discord,
			Mailer mailer, @Value("${lftall.web-url:http://localhost:3000}") String webUrl) {
		this.deliveries = deliveries;
		this.notifications = notifications;
		this.discord = discord;
		this.mailer = mailer;
		this.webUrl = webUrl;
	}

	// ─────────── 쌓기 (NotificationService.send 가 같은 트랜잭션에서 부름) ───────────

	public void enqueue(String kind, List<Created> created, Extras extras) {
		Map<UUID, Recipient> who = deliveries.recipients(created.stream().map(Created::userId).toList());
		for (Created c : created) {
			Recipient r = who.get(c.userId());
			if (r == null) {
				continue;
			}
			AlertPref pref = extras.always() ? new AlertPref(true, true) : prefs(r).get(kind);
			if (pref == null) { // 관리자 · 그 역할에 없는 종류 → DM · 이메일 대상 아님 (기록도 안 남김)
				continue;
			}
			String to = extras.emailTo() != null || r.active() ? extras.emailTo() : r.email();
			// 안 보낸 이유 — 관리자 알림 발송 기록 (V45). 정지 · 탈퇴 대기 > 스위치 꺼짐 > 디스코드 미연결
			String inactive = !r.active() && !extras.always() ? INACTIVE : null;
			if (extras.dm()) {
				String skip = inactive != null ? inactive
						: !pref.dm() ? SWITCH_OFF : r.discordId() == null ? NO_DISCORD : null;
				if (skip == null) {
					deliveries.insert(c.notificationId(), c.createdAt(), c.userId(), "DM", null, extras.note(),
							extras.inviteServerId(), extras.inviteFallback());
				}
				else {
					deliveries.skip(c.notificationId(), c.createdAt(), c.userId(), "DM", null, skip);
				}
			}
			if (extras.email()) {
				String skip = inactive != null ? inactive : !pref.email() ? SWITCH_OFF : null;
				if (skip == null) {
					deliveries.insert(c.notificationId(), c.createdAt(), c.userId(), "EMAIL", to, extras.note(), null,
							extras.inviteFallback());
				}
				else {
					deliveries.skip(c.notificationId(), c.createdAt(), c.userId(), "EMAIL", to, skip);
				}
			}
		}
	}

	private Map<String, AlertPref> prefs(Recipient r) {
		Map<String, AlertPref> defaults = NotificationService.DEFAULTS.get(r.role());
		if (defaults == null) {
			return Map.of();
		}
		Map<String, AlertPref> saved = notifications.prefs(r.userId());
		var out = new java.util.HashMap<String, AlertPref>(defaults);
		out.putAll(saved);
		return out;
	}

	// ─────────── 보내기 (DeliveryJob) ───────────

	/** 보낼 차례인 것 BATCH 개씩, 없을 때까지. 보낸(시도한) 개수 */
	public int sendDue() {
		int total = 0;
		List<Due> batch;
		do {
			batch = deliveries.claim(BATCH);
			batch.forEach(this::deliver);
			total += batch.size();
		}
		while (batch.size() == BATCH);
		return total;
	}

	private void deliver(Due d) {
		Content c = deliveries.content(d.notificationId(), d.notificationAt()).orElse(null);
		if (c == null) { // 90일이 지나 알림이 지워짐
			deliveries.fail(d.id(), "알림이 없음");
			return;
		}
		if ("DM".equals(d.channel())) {
			dm(d, c);
		}
		else {
			email(d, c);
		}
	}

	private void dm(Due d, Content c) {
		String discordId = deliveries.discordId(d.userId()).orElse(null);
		if (discordId == null) { // 그사이 연결 해제
			deliveries.skipped(d.id(), NO_DISCORD);
			return;
		}
		try {
			discord.sendDm(discordId, dm(c, d.note(), invite(d), d.notificationAt()));
			deliveries.sent(d.id());
			deliveries.markDm(d.notificationId(), d.notificationAt());
		}
		catch (DiscordException e) {
			fail(d, e.getMessage(), e.permanent());
		}
		catch (RuntimeException e) {
			fail(d, e.toString(), false);
		}
	}

	private void email(Due d, Content c) {
		String to = d.emailTo() != null ? d.emailTo() : deliveries.email(d.userId()).orElse(null);
		if (to == null) {
			deliveries.skipped(d.id(), NO_EMAIL);
			return;
		}
		try {
			mailer.send(mail(to, c, d.note(), d.inviteFallback()));
			deliveries.sent(d.id());
			deliveries.markDm(d.notificationId(), d.notificationAt());
		}
		catch (RuntimeException e) {
			fail(d, e.getMessage(), false);
		}
	}

	/** permanent 거나 횟수를 다 쓰면 FAILED, 아니면 다음 시도 */
	private void fail(Due d, String error, boolean permanent) {
		if (permanent || d.attempts() >= MAX_ATTEMPTS) {
			log.warn("{} 발송 포기 ({}회): {}", d.channel(), d.attempts(), error);
			deliveries.fail(d.id(), error);
		}
		else {
			deliveries.retryLater(d.id(), error);
		}
	}

	/** 클랜 가입 승인 DM: 봇이 1회용 초대 링크를 만들고, 안 되면 클랜에 저장된 링크 */
	private String invite(Due d) {
		if (d.inviteServerId() != null) {
			try {
				return discord.createInvite(d.inviteServerId());
			}
			catch (RuntimeException e) {
				log.info("초대 링크 만들기 실패 → 저장된 링크: {}", e.getMessage());
			}
		}
		return d.inviteFallback();
	}

	// ─────────── 문구 ───────────

	/** 박스 위 한 줄 = 제목 (휴대폰 알림에 보임), 박스 = 제목(누르면 사이트) · 본문 · 덧붙임 줄, 아래 = 안내 + 알림 시각 */
	Dm dm(Content c, String note, String invite, Instant at) {
		Lang lang = Lang.of(c.locale());
		String link = webUrl + lang.path(c.href());
		var body = new StringBuilder(c.body() == null ? "" : c.body());
		line(body, note(note, lang));
		var buttons = new ArrayList<Button>();
		buttons.add(new Button(c.cta(), link));
		if (invite != null) {
			buttons.add(new Button(lang.pick("클랜 디스코드 참가", "Join clan Discord"), invite));
		}
		// 디스코드는 인터넷에서 열리는 https 그림만 보여 줌 → 배포 뒤에만 로고
		String icon = webUrl.startsWith("https://") ? webUrl + "/brand/lftall-mark-512.png" : null;
		return new Dm(c.title(), c.title(), body.toString().strip(), COLORS.getOrDefault(c.kind(), 0x22D3EE), link,
				lang.pick(DM_FOOTER, DM_FOOTER_EN), icon, at, List.copyOf(buttons));
	}

	Mail mail(String to, Content c, String note, String invite) {
		Lang lang = Lang.of(c.locale());
		String link = webUrl + lang.path(c.href());
		String inviteLine = invite == null ? null
				: lang.pick("클랜 디스코드 초대 링크: ", "Clan Discord invite link: ") + invite;
		note = note(note, lang);
		var text = new StringBuilder(c.title());
		line(text, c.body());
		line(text, note);
		line(text, inviteLine);
		text.append("\n\n").append(c.cta()).append(": ").append(link);

		var html = new StringBuilder("<div style=\"font-family:sans-serif;font-size:15px;line-height:1.6\">")
				.append("<p style=\"font-size:17px;font-weight:700\">").append(esc(c.title())).append("</p>");
		for (String p : new String[] { c.body(), note, inviteLine }) {
			if (p != null && !p.isBlank()) {
				html.append("<p>").append(esc(p)).append("</p>");
			}
		}
		html.append("<p><a href=\"").append(esc(link))
				.append("\" style=\"display:inline-block;padding:10px 16px;background:#111;color:#fff;"
						+ "border-radius:8px;text-decoration:none\">")
				.append(esc(c.cta())).append("</a></p>")
				.append("<p style=\"color:#888;font-size:13px\">")
				.append(lang.pick("알림 설정에서 이메일 알림을 끌 수 있어요.", "You can turn off email alerts in notification settings."))
				.append("</p></div>");
		return new Mail(to, "[LFTALL] " + c.title(), text.toString(), html.toString());
	}

	/** 덧붙임 줄 — 영어 회원이면 "신청자 디스코드: " 앞말만 영어로 (디스코드 아이디는 그대로) */
	private static String note(String note, Lang lang) {
		return note != null && lang == Lang.EN && note.startsWith(APPLICANT_DISCORD)
				? "Applicant's Discord: " + note.substring(APPLICANT_DISCORD.length())
				: note;
	}

	private static void line(StringBuilder s, String text) {
		if (text != null && !text.isBlank()) {
			s.append('\n').append(text);
		}
	}

	private static String esc(String s) {
		return HtmlUtils.htmlEscape(s);
	}

}
