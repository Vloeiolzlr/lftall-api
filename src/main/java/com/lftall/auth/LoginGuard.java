package com.lftall.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.lftall.common.error.ApiException;
import com.lftall.common.security.SecurityAlerter;
import com.lftall.common.security.SecurityAlerter.Level;

/**
 * 로그인 시도 제한 (#235, 2026-12-29 결정). 일반 로그인 · 관리자 로그인 비밀번호 단계에 씀.
 * - 10분 안에 같은 IP 20번 · 같은 이메일 10번 틀리면 15분 동안 429 TOO_MANY_LOGINS (맞는 비밀번호여도)
 * - 없는 이메일도 똑같이 셈 + 같은 문구 → 가입 여부가 안 드러남
 * - 로그인에 성공하면 그 이메일 횟수는 지움 (IP 횟수는 그대로 — 여러 계정을 돌려 가며 넣는 공격)
 * - 막힐 때 · 관리자 로그인 실패 · 전체 실패 10분 50번 이상이면 #보안-알림
 * 기억은 메모리에만 (서버 1대, Redis 없음 · 재시작하면 처음부터)
 */
@Component
public class LoginGuard {

	static final Duration WINDOW = Duration.ofMinutes(10);
	static final Duration LOCK = Duration.ofMinutes(15);
	/** 기억하는 IP · 이메일 수 상한 (많은 IP 로 흩어 넣는 공격에도 메모리가 안 커지게) */
	private static final int MAX_KEYS = 20_000;

	private static final class Track {
		final ArrayDeque<Instant> fails = new ArrayDeque<>();
		Instant lockedUntil;
	}

	private final SecurityAlerter alerts;
	private final Clock clock;
	private final int ipLimit;
	private final int emailLimit;
	private final int burstLimit;
	private final Map<String, Track> tracks = new ConcurrentHashMap<>();
	/** 서버 전체 실패 (10분) — 급증 알림용 */
	private final ArrayDeque<Instant> allFails = new ArrayDeque<>();

	@Autowired
	public LoginGuard(SecurityAlerter alerts, @Value("${lftall.auth.login-limit.ip:20}") int ipLimit,
			@Value("${lftall.auth.login-limit.email:10}") int emailLimit,
			@Value("${lftall.auth.login-limit.burst-alert:50}") int burstLimit) {
		this(alerts, Clock.systemUTC(), ipLimit, emailLimit, burstLimit);
	}

	LoginGuard(SecurityAlerter alerts, Clock clock, int ipLimit, int emailLimit, int burstLimit) {
		this.alerts = alerts;
		this.clock = clock;
		this.ipLimit = ipLimit;
		this.emailLimit = emailLimit;
		this.burstLimit = burstLimit;
	}

	/** 비밀번호를 보기 전에 — IP 나 이메일이 막혀 있으면 429 */
	public void check(String ip, String email) {
		Instant now = clock.instant();
		if (locked(ipKey(ip), now) || locked(emailKey(email), now)) {
			throw tooMany();
		}
	}

	/** 비밀번호가 틀림 (없는 이메일 포함). admin = 관리자 로그인 화면, knownEmail = 가입된 이메일인지 (알림에만) */
	public void fail(String ip, String email, boolean admin, boolean knownEmail) {
		Instant now = clock.instant();
		String where = admin ? "관리자 로그인" : "로그인";
		if (count(ipKey(ip), ipLimit, now)) {
			alerts.alert(Level.MEDIUM, "LOCK|IP|" + ip, "로그인 차단", "IP `" + ip + "` 15분 차단",
					"10분 안에 " + ipLimit + "번 틀림 (" + where + ")\n마지막 이메일: " + SecurityAlerter.maskEmail(email));
		}
		if (count(emailKey(email), emailLimit, now)) {
			alerts.alert(Level.MEDIUM, "LOCK|EMAIL|" + emailKey(email), "로그인 차단",
					"이메일 " + SecurityAlerter.maskEmail(email) + " 15분 차단",
					"10분 안에 " + emailLimit + "번 틀림 (" + where + ")\n가입된 이메일: " + (knownEmail ? "예" : "아니오")
							+ "\n마지막 IP: `" + ip + "`");
		}
		if (admin) {
			alerts.alert(Level.HIGH, "ADMIN_FAIL|" + ip, "관리자 로그인 실패", "관리자 로그인 비밀번호 틀림",
					"IP: `" + ip + "`\n이메일: " + SecurityAlerter.maskEmail(email) + "\n본인이 아니면 비밀번호를 바꿔 주세요");
		}
		int total;
		synchronized (allFails) {
			allFails.addLast(now);
			trim(allFails, now);
			total = allFails.size();
		}
		if (total >= burstLimit) {
			alerts.alert(Level.HIGH, "BURST", "로그인 실패 급증", "10분 동안 로그인 실패 " + total + "번",
					"여러 IP · 계정으로 나눠 넣는 공격일 수 있어요\n마지막 IP: `" + ip + "`");
		}
		if (tracks.size() > MAX_KEYS) {
			prune(now);
		}
	}

	/** 로그인 성공 — 그 이메일 횟수를 지움 */
	public void success(String email) {
		tracks.remove(emailKey(email));
	}

	/** 틀린 횟수 +1. 이번에 막히게 됐으면 true */
	private boolean count(String key, int limit, Instant now) {
		Track t = tracks.computeIfAbsent(key, k -> new Track());
		synchronized (t) {
			trim(t.fails, now);
			t.fails.addLast(now);
			if (t.fails.size() >= limit && (t.lockedUntil == null || !t.lockedUntil.isAfter(now))) {
				t.lockedUntil = now.plus(LOCK);
				t.fails.clear();
				return true;
			}
			return false;
		}
	}

	private boolean locked(String key, Instant now) {
		Track t = tracks.get(key);
		if (t == null) {
			return false;
		}
		synchronized (t) {
			return t.lockedUntil != null && t.lockedUntil.isAfter(now);
		}
	}

	private static void trim(ArrayDeque<Instant> q, Instant now) {
		Instant from = now.minus(WINDOW);
		while (!q.isEmpty() && !q.peekFirst().isAfter(from)) {
			q.pollFirst();
		}
	}

	/** 막힘도 없고 10분 안 실패도 없는 줄 지우기. 그래도 넘치면 막히지 않은 줄을 모두 지움 */
	private void prune(Instant now) {
		tracks.values().removeIf(t -> {
			synchronized (t) {
				trim(t.fails, now);
				return t.fails.isEmpty() && (t.lockedUntil == null || !t.lockedUntil.isAfter(now));
			}
		});
		if (tracks.size() > MAX_KEYS) {
			tracks.values().removeIf(t -> {
				synchronized (t) {
					return t.lockedUntil == null || !t.lockedUntil.isAfter(now);
				}
			});
		}
	}

	private static String ipKey(String ip) {
		return "ip:" + (ip == null ? "" : ip);
	}

	private static String emailKey(String email) {
		return "email:" + (email == null ? "" : email.trim().toLowerCase(Locale.ROOT));
	}

	private static ApiException tooMany() {
		return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_LOGINS",
				"로그인을 너무 여러 번 시도했어요. 15분 뒤에 다시 해 주세요");
	}

}
