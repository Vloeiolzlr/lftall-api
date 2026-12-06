package com.lftall.common.error;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.lftall.discord.DiscordClient;
import com.lftall.discord.DiscordClient.Dm;

/**
 * 에러 → 공식 디스코드 비공개 채널 (#158, 2026-12-06 결정).
 * api 500 · 예약 작업 실패 → #api-에러, 웹 화면 에러(브라우저 보고) → #웹-에러.
 * - 같은 에러(key)는 10분에 한 번만. 그 사이 몇 번 더 났는지는 다음 알림 footer 에 「그동안 N번 더」
 * - 채널마다 1시간에 30건까지. 넘으면 버리고 다음 알림에 「상한으로 N건 생략」
 * - 보내기는 뒤(전용 스레드)에서 — 요청을 느리게 하지 않고, 디스코드가 안 돼도 로그만 남김 (다시 알리지 않음)
 * - 이메일처럼 보이는 글자는 가림. 쿠키 · 토큰 · 쿼리 문자열은 애초에 넘기지 않음
 * 채널 id 가 비면 그 채널은 안 보냄. 기억은 메모리에만 (재시작하면 처음부터 — 알림이라 괜찮음)
 */
@Component
public class ErrorAlerter {

	private static final Logger log = LoggerFactory.getLogger(ErrorAlerter.class);

	public enum Channel {
		API, WEB
	}

	static final Duration DEDUPE = Duration.ofMinutes(10);
	static final int HOURLY_CAP = 30;
	static final int RED = 0xEF4444;
	private static final int MAX_KEYS = 1000;
	private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");

	/** 같은 에러를 마지막으로 보낸 시각 + 그 뒤 안 보내고 센 횟수 */
	private static final class Seen {
		Instant sentAt;
		int skipped;
	}

	/** 채널별 1시간 창 */
	private static final class Window {
		Instant start;
		int sent;
		int dropped;
	}

	private final DiscordClient discord;
	private final Map<Channel, String> channels;
	private final Executor executor;
	private final Clock clock;
	private final Map<String, Seen> seen = new ConcurrentHashMap<>();
	private final Map<Channel, Window> windows = new ConcurrentHashMap<>();

	@Autowired
	public ErrorAlerter(DiscordClient discord,
			@Value("${lftall.discord.api-error-channel-id:}") String apiChannel,
			@Value("${lftall.discord.web-error-channel-id:}") String webChannel) {
		this(discord, apiChannel, webChannel, Executors.newSingleThreadExecutor(r -> {
			Thread t = new Thread(r, "error-alert");
			t.setDaemon(true);
			return t;
		}), Clock.systemUTC());
	}

	ErrorAlerter(DiscordClient discord, String apiChannel, String webChannel, Executor executor, Clock clock) {
		this.discord = discord;
		this.channels = new ConcurrentHashMap<>();
		if (apiChannel != null && !apiChannel.isBlank()) {
			channels.put(Channel.API, apiChannel.trim());
		}
		if (webChannel != null && !webChannel.isBlank()) {
			channels.put(Channel.WEB, webChannel.trim());
		}
		this.executor = executor;
		this.clock = clock;
	}

	/**
	 * api 쪽 에러 하나. where = "POST /api/players/me" 또는 "예약 작업 PostingAnnounceJob.announce",
	 * key 에 쓸 pattern = "/api/players/{id}" 처럼 id 를 뺀 모양 (없으면 where), userId 는 로그인했을 때만
	 */
	public void api(Throwable e, String where, String pattern, UUID userId) {
		Throwable root = root(e);
		String key = "API|" + (pattern == null ? where : pattern) + "|" + e.getClass().getName() + "|" + firstOurFrame(e);
		var body = new StringBuilder("`").append(clean(where, 200)).append('`');
		if (userId != null) {
			body.append("\n회원 `").append(userId).append('`');
		}
		if (root != e) {
			body.append("\n원인: ").append(root.getClass().getSimpleName()).append(": ").append(clean(root.getMessage(), 300));
		}
		List<String> frames = ourFrames(e, 5);
		if (!frames.isEmpty()) {
			body.append("\n```\n").append(String.join("\n", frames)).append("\n```");
		}
		String title = e.getClass().getSimpleName() + ": " + clean(e.getMessage(), 200);
		send(Channel.API, key, "🚨 api 에러", title, body.toString());
	}

	/** 웹 화면 에러 (브라우저가 보고한 값 — 꾸며졌을 수 있음). kind = PAGE · GLOBAL */
	public void web(String kind, String message, String digest, String path, String browser, UUID userId) {
		String msg = clean(message, 300);
		String key = "WEB|" + kind + "|" + (digest != null && !digest.isBlank() ? digest : msg.replaceAll("\\d+", "#"));
		var body = new StringBuilder("`").append(clean(path, 200)).append('`');
		body.append("\n화면: ").append("GLOBAL".equals(kind) ? "global-error (전체)" : "error (본문)");
		if (digest != null && !digest.isBlank()) {
			body.append("\ndigest `").append(clean(digest, 40)).append("` (Vercel 로그에서 검색)");
		}
		if (browser != null && !browser.isBlank()) {
			body.append("\n브라우저: ").append(clean(browser, 150));
		}
		if (userId != null) {
			body.append("\n회원 `").append(userId).append('`');
		}
		send(Channel.WEB, key, "🧯 웹 화면 에러", msg.isEmpty() ? "(메시지 없음)" : msg, body.toString());
	}

	private void send(Channel channel, String key, String text, String title, String body) {
		String channelId = channels.get(channel);
		if (channelId == null) {
			return;
		}
		Instant now = clock.instant();
		int skipped;
		int dropped;
		synchronized (this) {
			Seen s = seen.computeIfAbsent(key, k -> new Seen());
			if (s.sentAt != null && s.sentAt.plus(DEDUPE).isAfter(now)) {
				s.skipped++;
				return;
			}
			Window w = windows.computeIfAbsent(channel, c -> new Window());
			if (w.start == null || !w.start.plus(Duration.ofHours(1)).isAfter(now)) {
				w.start = now;
				w.sent = 0;
			}
			if (w.sent >= HOURLY_CAP) {
				w.dropped++;
				return;
			}
			w.sent++;
			dropped = w.dropped;
			w.dropped = 0;
			skipped = s.skipped;
			s.skipped = 0;
			s.sentAt = now;
			prune(now);
		}
		List<String> notes = new ArrayList<>();
		if (skipped > 0) {
			notes.add("그동안 " + skipped + "번 더");
		}
		if (dropped > 0) {
			notes.add("상한으로 " + dropped + "건 생략");
		}
		Dm dm = new Dm(text, cut(title, 250), body, RED, null, notes.isEmpty() ? null : String.join(" · ", notes),
				null, now, List.of());
		executor.execute(() -> {
			try {
				discord.sendToChannel(channelId, dm);
			}
			catch (RuntimeException ex) {
				log.warn("에러 알림을 디스코드에 못 보냄: {}", ex.toString());
			}
		});
	}

	/** 오래된 기억 지우기 (같은 에러 창이 지난 것) */
	private void prune(Instant now) {
		if (seen.size() > MAX_KEYS) {
			seen.values().removeIf(s -> s.sentAt == null || !s.sentAt.plus(DEDUPE).isAfter(now));
		}
	}

	private static Throwable root(Throwable e) {
		Throwable t = e;
		for (int i = 0; i < 20 && t.getCause() != null && t.getCause() != t; i++) {
			t = t.getCause();
		}
		return t;
	}

	private static String firstOurFrame(Throwable e) {
		List<String> f = ourFrames(e, 1);
		return f.isEmpty() ? "" : f.get(0);
	}

	/** 우리 코드(com.lftall) 줄만, 위에서부터 n개. 원인 쪽에 있으면 거기서 */
	private static List<String> ourFrames(Throwable e, int n) {
		List<String> out = new ArrayList<>();
		for (Throwable t = e; t != null && out.isEmpty(); t = t.getCause() == t ? null : t.getCause()) {
			for (StackTraceElement el : t.getStackTrace()) {
				if (el.getClassName().startsWith("com.lftall.") && !el.getClassName().contains("$$")) {
					String cls = el.getClassName().substring(el.getClassName().lastIndexOf('.') + 1);
					out.add(cls + "." + el.getMethodName() + ":" + el.getLineNumber());
					if (out.size() >= n) {
						break;
					}
				}
			}
		}
		return out;
	}

	/** null → "", 이메일 가림, 백틱(디스코드 코드 블록 깨짐) 바꿈, 길이 자름 */
	static String clean(String s, int max) {
		if (s == null) {
			return "";
		}
		String v = EMAIL.matcher(s).replaceAll("***@***").replace('`', '\'').strip();
		return cut(v, max);
	}

	private static String cut(String s, int max) {
		return s.length() <= max ? s : s.substring(0, max - 1) + "…";
	}

}
