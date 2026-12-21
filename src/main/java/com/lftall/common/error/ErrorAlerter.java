package com.lftall.common.error;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.sql.DataSource;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.lftall.discord.DiscordClient;
import com.lftall.discord.DiscordClient.Dm;
import com.zaxxer.hikari.HikariDataSource;

/**
 * 에러 → 공식 디스코드 비공개 채널 (#158, 2026-12-06 결정).
 * api 500 · 예약 작업 실패 → #api-에러, 웹 화면 에러(브라우저 보고) → #웹-에러.
 * - 같은 에러(key)는 10분에 한 번만. 그 사이 몇 번 더 났는지는 다음 알림 footer 에 「그동안 N번 더」
 * - 채널마다 1시간에 30건까지. 넘으면 버리고 다음 알림에 「상한으로 N건 생략」
 * - 보내기는 뒤(전용 스레드)에서 — 요청을 느리게 하지 않고, 디스코드가 안 돼도 로그만 남김 (다시 알리지 않음)
 * - 이메일처럼 보이는 글자는 가림. 쿠키 · 토큰 · 쿼리 문자열은 애초에 넘기지 않음
 * 채널 id 가 비면 그 채널은 안 보냄. 기억은 메모리에만 (재시작하면 처음부터 — 알림이라 괜찮음)
 * 심각도 (#160): 🔴 심각 = DB 연결 · 메모리 부족 같은 서버 전체 문제, 🟠 보통 = 그 밖의 api 500 · 예약 작업, 🟡 낮음 = 웹 화면.
 * 10분에 10번 넘게 났으면 한 단계 올림. DB 에러면 커넥션 풀 상태(사용 중 · 전체 · 대기)를 붙임. 비밀번호 · 접속 주소는 절대 안 붙임
 * 누가 겪었나 (#ISSUE): 회원은 「회원: 닉네임 (선수) · id」(이름은 알림 스레드에서 찾음, DB 에러 때는 안 찾음),
 * 비회원 웹 에러는 「비회원 · 방문자 a3f9」(익명 방문자 ID 를 섞은 값 앞 4자리 — 원문은 안 받음), 그 밖은 「비회원」.
 * 묶여서 안 보낸 동안 겪은 사람 수도 footer 에 「그동안 7번 더 (회원 1명 · 방문자 2명 · 비회원 4번)」
 */
@Component
public class ErrorAlerter {

	private static final Logger log = LoggerFactory.getLogger(ErrorAlerter.class);

	public enum Channel {
		API, WEB
	}

	/** 심각도 — 박스 색 · 맨 앞 글자 */
	public enum Severity {
		CRITICAL("🔴 심각", 0xDC2626), MEDIUM("🟠 보통", 0xF97316), LOW("🟡 낮음", 0xEAB308);

		final String label;
		final int color;

		Severity(String label, int color) {
			this.label = label;
			this.color = color;
		}

		Severity up() {
			return this == LOW ? MEDIUM : CRITICAL;
		}
	}

	/** 10분 동안 이만큼 넘게 나면 심각도 한 단계 올림 */
	static final int BUMP_AT = 10;

	static final Duration DEDUPE = Duration.ofMinutes(10);
	static final int HOURLY_CAP = 30;
	private static final int MAX_KEYS = 1000;
	private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");

	/** 같은 에러를 마지막으로 보낸 시각 + 그 뒤 안 보내고 센 횟수 + 그동안 겪은 사람 */
	private static final class Seen {
		Instant sentAt;
		int skipped;
		final Set<String> members = new HashSet<>();
		final Set<String> visitors = new HashSet<>();
		int unknown;

		void reset() {
			skipped = 0;
			members.clear();
			visitors.clear();
			unknown = 0;
		}
	}

	/** 누가 겪었나. userId = 로그인 회원, visitor = 비회원 방문자 표시(4자리), 둘 다 null 이면 모르는 비회원. job = 예약 작업 (사람 없음) */
	private record Who(UUID userId, String visitor, boolean job, boolean lookup) {

		static final Who JOB = new Who(null, null, true, false);
	}

	/** 사람 수를 세는 상한 (기억이 너무 커지지 않게) */
	private static final int MAX_PEOPLE = 100;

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
	private final Supplier<String> dbState;
	private final Function<UUID, String> memberName;
	private final Map<String, Seen> seen = new ConcurrentHashMap<>();
	private final Map<Channel, Window> windows = new ConcurrentHashMap<>();

	@Autowired
	public ErrorAlerter(DiscordClient discord,
			@Value("${lftall.discord.api-error-channel-id:}") String apiChannel,
			@Value("${lftall.discord.web-error-channel-id:}") String webChannel, ObjectProvider<DataSource> dataSource,
			ObjectProvider<AlertMembers> members) {
		this(discord, apiChannel, webChannel, Executors.newSingleThreadExecutor(r -> {
			Thread t = new Thread(r, "error-alert");
			t.setDaemon(true);
			return t;
		}), Clock.systemUTC(), () -> poolState(dataSource.getIfAvailable()), id -> {
			AlertMembers m = members.getIfAvailable();
			return m == null ? null : m.label(id);
		});
	}

	ErrorAlerter(DiscordClient discord, String apiChannel, String webChannel, Executor executor, Clock clock) {
		this(discord, apiChannel, webChannel, executor, clock, () -> null, id -> null);
	}

	ErrorAlerter(DiscordClient discord, String apiChannel, String webChannel, Executor executor, Clock clock,
			Supplier<String> dbState) {
		this(discord, apiChannel, webChannel, executor, clock, dbState, id -> null);
	}

	ErrorAlerter(DiscordClient discord, String apiChannel, String webChannel, Executor executor, Clock clock,
			Supplier<String> dbState, Function<UUID, String> memberName) {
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
		this.dbState = dbState;
		this.memberName = memberName;
	}

	/**
	 * api 쪽 에러 하나. where = "POST /api/players/me" 또는 "예약 작업 PostingAnnounceJob.announce",
	 * key 에 쓸 pattern = "/api/players/{id}" 처럼 id 를 뺀 모양 (없으면 where), userId 는 로그인했을 때만 (없으면 「비회원」)
	 */
	public void api(Throwable e, String where, String pattern, UUID userId) {
		api(e, where, pattern, new Who(userId, null, false, !isDb(e)));
	}

	/** 예약 작업 실패 (사람 줄 없음). where = "예약 작업" */
	public void job(Throwable e, String where) {
		api(e, where, null, Who.JOB);
	}

	private void api(Throwable e, String where, String pattern, Who who) {
		Throwable root = root(e);
		String key = "API|" + (pattern == null ? where : pattern) + "|" + e.getClass().getName() + "|" + firstOurFrame(e);
		var body = new StringBuilder("`").append(clean(where, 200)).append('`');
		if (root != e) {
			body.append("\n원인: ").append(root.getClass().getSimpleName()).append(": ").append(clean(root.getMessage(), 300));
		}
		boolean db = isDb(e);
		Severity severity = db || isFatal(e) ? Severity.CRITICAL : Severity.MEDIUM;
		if (db) {
			String pool = dbState.get();
			if (pool != null) {
				body.append("\nDB 연결: ").append(pool);
			}
		}
		List<String> frames = ourFrames(e, 10);
		if (!frames.isEmpty()) {
			body.append("\n우리 코드\n```\n").append(String.join("\n", frames)).append("\n```");
		}
		if (root != e || frames.isEmpty()) {
			body.append("\n원인 위치\n```\n").append(String.join("\n", topFrames(root, 5))).append("\n```");
		}
		String title = e.getClass().getSimpleName() + ": " + clean(e.getMessage(), 200);
		send(Channel.API, severity, key, "api 에러", title, body.toString(), who);
	}

	/**
	 * 웹 화면 에러 (브라우저가 보고한 값 — 꾸며졌을 수 있음). kind = PAGE · GLOBAL.
	 * userId = 로그인 회원, visitor = 비회원의 방문자 표시 4자리 (회원이면 무시 — 방문자 ID 는 회원 정보와 연결하지 않음)
	 */
	public void web(String kind, String message, String digest, String path, String browser, UUID userId,
			String visitor) {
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
		Who who = new Who(userId, userId == null && visitor != null && !visitor.isBlank() ? clean(visitor, 8) : null,
				false, true);
		send(Channel.WEB, Severity.LOW, key, "웹 화면 에러", msg.isEmpty() ? "(메시지 없음)" : msg, body.toString(), who);
	}

	private void send(Channel channel, Severity severity, String key, String text, String title, String body, Who who) {
		String channelId = channels.get(channel);
		if (channelId == null) {
			return;
		}
		Instant now = clock.instant();
		int skipped;
		int dropped;
		String people;
		synchronized (this) {
			Seen s = seen.computeIfAbsent(key, k -> new Seen());
			if (s.sentAt != null && s.sentAt.plus(DEDUPE).isAfter(now)) {
				s.skipped++;
				count(s, who);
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
			people = people(s);
			s.reset();
			s.sentAt = now;
			prune(now);
		}
		List<String> notes = new ArrayList<>();
		if (skipped > 0) {
			notes.add("그동안 " + skipped + "번 더" + (people == null ? "" : " (" + people + ")"));
		}
		if (dropped > 0) {
			notes.add("상한으로 " + dropped + "건 생략");
		}
		Severity level = skipped >= BUMP_AT ? severity.up() : severity;
		String footer = notes.isEmpty() ? null : String.join(" · ", notes);
		executor.execute(() -> {
			try {
				Dm dm = new Dm(level.label + " · " + text, cut(title, 250), withWho(body, who), level.color, null, footer,
						null, now, List.of());
				discord.sendToChannel(channelId, dm);
			}
			catch (RuntimeException ex) {
				log.warn("에러 알림을 디스코드에 못 보냄: {}", ex.toString());
			}
		});
	}

	/** 묶인 동안 겪은 사람 세기 (예약 작업은 안 셈) */
	private static void count(Seen s, Who who) {
		if (who.job()) {
			return;
		}
		if (who.userId() != null) {
			if (s.members.size() < MAX_PEOPLE) {
				s.members.add(who.userId().toString());
			}
		}
		else if (who.visitor() != null) {
			if (s.visitors.size() < MAX_PEOPLE) {
				s.visitors.add(who.visitor());
			}
		}
		else {
			s.unknown++;
		}
	}

	/** "회원 1명 · 방문자 2명 · 비회원 4번" (비회원 = 방문자 표시 없는 비회원, 사람 수는 모름. 센 게 없으면 null) */
	private static String people(Seen s) {
		List<String> parts = new ArrayList<>();
		if (!s.members.isEmpty()) {
			parts.add("회원 " + s.members.size() + "명");
		}
		if (!s.visitors.isEmpty()) {
			parts.add("방문자 " + s.visitors.size() + "명");
		}
		if (s.unknown > 0) {
			parts.add("비회원 " + s.unknown + "번");
		}
		return parts.isEmpty() ? null : String.join(" · ", parts);
	}

	/** 첫 줄(주소) 바로 밑에 누가 겪었는지 한 줄. 회원 이름은 여기(알림 스레드)서 찾음 */
	private String withWho(String body, Who who) {
		if (who.job()) {
			return body;
		}
		String line;
		if (who.userId() != null) {
			String name = null;
			if (who.lookup()) {
				try {
					name = memberName.apply(who.userId());
				}
				catch (RuntimeException ignored) {
					// 이름을 못 찾아도 id 로 보냄
				}
			}
			line = (name == null ? "회원 " : "회원: " + name + " · ") + "`" + who.userId() + "`";
		}
		else {
			line = who.visitor() == null ? "비회원" : "비회원 · 방문자 `" + who.visitor() + "`";
		}
		int nl = body.indexOf('\n');
		return nl < 0 ? body + "\n" + line : body.substring(0, nl + 1) + line + body.substring(nl);
	}

	/** 오래된 기억 지우기 (같은 에러 창이 지난 것) */
	private void prune(Instant now) {
		if (seen.size() > MAX_KEYS) {
			seen.values().removeIf(s -> s.sentAt == null || !s.sentAt.plus(DEDUPE).isAfter(now));
		}
	}

	/** DB 에 못 붙거나 연결이 끊긴 에러 (이름으로 판단 — 원인 사슬 전체) */
	static boolean isDb(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
			String n = t.getClass().getName();
			if (n.endsWith("CannotCreateTransactionException") || n.endsWith("DataAccessResourceFailureException")
					|| n.endsWith("SQLTransientConnectionException") || n.endsWith("JDBCConnectionException")
					|| n.endsWith("CannotGetJdbcConnectionException") || n.endsWith("PSQLException")
							&& String.valueOf(t.getMessage()).toLowerCase().contains("connection")) {
				return true;
			}
		}
		return false;
	}

	/** 서버 전체가 위험한 에러 (메모리 · 스택 넘침 등 Error) */
	private static boolean isFatal(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
			if (t instanceof VirtualMachineError) {
				return true;
			}
		}
		return false;
	}

	/** Hikari 커넥션 풀 상태 — "사용 중 10 / 전체 10 · 대기 4". 풀이 아직 없으면 null. 주소 · 계정은 안 씀 */
	static String poolState(DataSource ds) {
		try {
			if (ds instanceof HikariDataSource h && h.getHikariPoolMXBean() != null) {
				var p = h.getHikariPoolMXBean();
				return "사용 중 " + p.getActiveConnections() + " / 전체 " + p.getTotalConnections() + " (최대 "
						+ h.getMaximumPoolSize() + ") · 대기 " + p.getThreadsAwaitingConnection();
			}
		}
		catch (RuntimeException ignored) {
			// 상태를 못 읽어도 알림은 보냄
		}
		return null;
	}

	/** 아무 패키지나 위에서부터 n줄 (원인 에러가 어디서 났는지) */
	private static List<String> topFrames(Throwable t, int n) {
		List<String> out = new ArrayList<>();
		for (StackTraceElement el : t.getStackTrace()) {
			String cls = el.getClassName().substring(el.getClassName().lastIndexOf('.') + 1);
			out.add(cls + "." + el.getMethodName() + ":" + el.getLineNumber());
			if (out.size() >= n) {
				break;
			}
		}
		if (out.isEmpty()) {
			out.add("(위치 정보 없음)");
		}
		return out;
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
