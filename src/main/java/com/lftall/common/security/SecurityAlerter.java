package com.lftall.common.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.lftall.discord.DiscordClient;
import com.lftall.discord.DiscordClient.Dm;

/**
 * 공격 의심 → 공식 디스코드 비공개 채널 #보안-알림 (#235, 2026-12-29 결정).
 * 로그인 차단 · 관리자 로그인 실패 · 로그인 실패 급증 · 요청 급증을 알림.
 * - 같은 알림(key)은 10분에 한 번. 그 사이 몇 번 더 났는지는 다음 알림 footer 에 「그동안 N번 더」
 * - 1시간에 30건까지 (넘으면 버리고 다음 알림에 「상한으로 N건 생략」)
 * - 보내기는 뒤(전용 스레드)에서 — 로그인 응답을 느리게 하지 않음. 디스코드가 안 돼도 로그만
 * 채널 id 가 비면 안 보냄. 기억은 메모리에만 (재시작하면 처음부터)
 */
@Component
public class SecurityAlerter {

	private static final Logger log = LoggerFactory.getLogger(SecurityAlerter.class);

	public enum Level {
		HIGH("🔴 위험", 0xDC2626), MEDIUM("🟠 주의", 0xF97316);

		final String label;
		final int color;

		Level(String label, int color) {
			this.label = label;
			this.color = color;
		}
	}

	static final Duration DEDUPE = Duration.ofMinutes(10);
	static final int HOURLY_CAP = 30;
	private static final int MAX_KEYS = 1000;

	private static final class Seen {
		Instant sentAt;
		int skipped;
	}

	private final DiscordClient discord;
	private final String channelId;
	private final Executor executor;
	private final Clock clock;
	private final Map<String, Seen> seen = new ConcurrentHashMap<>();
	private Instant windowStart;
	private int windowSent;
	private int windowDropped;

	@Autowired
	public SecurityAlerter(DiscordClient discord, @Value("${lftall.discord.security-channel-id:}") String channelId) {
		this(discord, channelId, Executors.newSingleThreadExecutor(r -> {
			Thread t = new Thread(r, "security-alert");
			t.setDaemon(true);
			return t;
		}), Clock.systemUTC());
	}

	SecurityAlerter(DiscordClient discord, String channelId, Executor executor, Clock clock) {
		this.discord = discord;
		this.channelId = channelId == null || channelId.isBlank() ? null : channelId.trim();
		this.executor = executor;
		this.clock = clock;
	}

	/** 알림 하나. key 가 같으면 10분에 한 번만 (예: "LOCK|IP|1.2.3.4") */
	public void alert(Level level, String key, String text, String title, String body) {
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
			if (windowStart == null || !windowStart.plus(Duration.ofHours(1)).isAfter(now)) {
				windowStart = now;
				windowSent = 0;
			}
			if (windowSent >= HOURLY_CAP) {
				windowDropped++;
				return;
			}
			windowSent++;
			dropped = windowDropped;
			windowDropped = 0;
			skipped = s.skipped;
			s.skipped = 0;
			s.sentAt = now;
			if (seen.size() > MAX_KEYS) {
				seen.values().removeIf(x -> x.sentAt == null || !x.sentAt.plus(DEDUPE).isAfter(now));
			}
		}
		String footer = skipped > 0 ? "그동안 " + skipped + "번 더" : null;
		if (dropped > 0) {
			footer = (footer == null ? "" : footer + " · ") + "상한으로 " + dropped + "건 생략";
		}
		Dm dm = new Dm(level.label + " · " + text, cut(title, 250), body, level.color, null, footer, null, now,
				List.of());
		executor.execute(() -> {
			try {
				discord.sendToChannel(channelId, dm);
			}
			catch (RuntimeException ex) {
				log.warn("보안 알림을 디스코드에 못 보냄: {}", ex.toString());
			}
		});
	}

	/** 이메일 가리기: "abcd@gmail.com" → "ab***@gmail.com" (이메일 모양이 아니면 앞 2글자 + ***) */
	public static String maskEmail(String email) {
		if (email == null) {
			return "(없음)";
		}
		String e = email.trim();
		int at = e.indexOf('@');
		String local = at < 0 ? e : e.substring(0, at);
		String head = local.length() <= 2 ? local.substring(0, Math.min(1, local.length())) : local.substring(0, 2);
		return cut(head + "***" + (at < 0 ? "" : e.substring(at)), 80);
	}

	private static String cut(String s, int max) {
		return s.length() > max ? s.substring(0, max - 1) + "…" : s;
	}

}
