package com.lftall.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.lftall.discord.FakeDiscordClient;

// 에러 → 디스코드 (#158): 채널 나눔 · 10분에 한 번 · 시간당 상한 · 이메일 가림 · 채널 id 없으면 안 보냄
// 심각도 (#160): DB 연결 🔴 + 풀 상태 · 그 밖 api 🟠 · 웹 🟡 · 10분에 10번 넘으면 한 단계 올림
// 누가 겪었나 (#ISSUE): 회원 닉네임 · 비회원 방문자 4자리 · 묶인 동안 사람 수 · 예약 작업은 사람 줄 없음
class ErrorAlerterTest {

	static final String API = "1579000000000000001";
	static final String WEB = "1579000000000000002";

	/** 시간을 손으로 움직이는 시계 */
	static final class TestClock extends Clock {
		Instant now = Instant.parse("2026-12-06T10:00:00Z");

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		void plus(Duration d) {
			now = now.plus(d);
		}
	}

	final FakeDiscordClient discord = new FakeDiscordClient();
	final TestClock clock = new TestClock();
	final ErrorAlerter alerter = new ErrorAlerter(discord, API, WEB, Runnable::run, clock);

	@Test
	void api_에러는_api_채널로_같은_에러는_10분에_한_번() {
		UUID user = UUID.randomUUID();
		for (int i = 0; i < 3; i++) {
			alerter.api(boom("터짐 user@mail.com"), "GET /api/players/abc", "/api/players/{id}", user);
		}
		assertThat(discord.channelPosts()).singleElement().satisfies(p -> {
			assertThat(p.userId()).isEqualTo(API);
			assertThat(p.dm().text()).isEqualTo("🟠 보통 · api 에러");
			assertThat(p.dm().title()).isEqualTo("IllegalStateException: 터짐 ***@***").doesNotContain("user@mail.com");
			assertThat(p.dm().body()).contains("`GET /api/players/abc`", "회원 `" + user + "`", "ErrorAlerterTest.boom");
			assertThat(p.dm().footer()).isNull();
		});

		// 10분 지나면 다시, 그동안 2번 더
		clock.plus(Duration.ofMinutes(10));
		alerter.api(boom("터짐"), "GET /api/players/xyz", "/api/players/{id}", null);
		assertThat(discord.channelPosts()).hasSize(2);
		assertThat(discord.channelPosts().get(1).dm().footer()).isEqualTo("그동안 2번 더 (회원 1명)");
		assertThat(discord.channelPosts().get(1).dm().body()).contains("\n비회원\n").doesNotContain("회원 `");
	}

	@Test
	void 웹_에러는_웹_채널로_digest_로_묶음() {
		alerter.web("PAGE", "Cannot read properties of undefined", "123abc", "/players/1", "Chrome 131 / Windows", null, null);
		alerter.web("PAGE", "Cannot read properties of undefined", "123abc", "/players/2", "Chrome 131 / Windows", null, null);
		alerter.web("GLOBAL", "다른 에러", null, "/", null, null, null);
		assertThat(discord.channelPosts()).hasSize(2).allSatisfy(p -> assertThat(p.userId()).isEqualTo(WEB));
		assertThat(discord.channelPosts().get(0).dm().body()).contains("`/players/1`", "digest `123abc`", "Chrome 131");
	}

	@Test
	void 채널마다_시간당_30건까지() {
		for (int i = 0; i < 35; i++) {
			alerter.web("PAGE", "에러 종류 " + (char) ('A' + i), null, "/", null, null, null);
		}
		assertThat(discord.channelPosts()).hasSize(ErrorAlerter.HOURLY_CAP);

		clock.plus(Duration.ofHours(1));
		alerter.web("PAGE", "새 에러", null, "/", null, null, null);
		assertThat(discord.channelPosts()).hasSize(ErrorAlerter.HOURLY_CAP + 1);
		assertThat(discord.channelPosts().getLast().dm().footer()).isEqualTo("상한으로 5건 생략");
	}

	@Test
	void 채널_id_가_비면_안_보내고_디스코드가_안_돼도_예외_없음() {
		var off = new ErrorAlerter(discord, "", null, Runnable::run, clock);
		off.api(boom("x"), "GET /api/x", null, null);
		off.web("PAGE", "x", null, "/", null, null, null);
		assertThat(discord.channelPosts()).isEmpty();

		var failing = new ErrorAlerter(discord, "1579000000000000500", WEB, Runnable::run, clock);
		failing.api(boom("x"), "GET /api/x", null, null); // FakeDiscordClient: ...500 채널은 실패
		assertThat(discord.channelPosts()).isEmpty();
	}

	@Test
	void DB_연결_에러는_심각_풀_상태를_붙임() {
		var withPool = new ErrorAlerter(discord, API, WEB, Runnable::run, clock, () -> "사용 중 10 / 전체 10 (최대 10) · 대기 4");
		var db = new org.springframework.transaction.CannotCreateTransactionException("Could not open JPA EntityManager",
				new java.sql.SQLTransientConnectionException("lftall-hikari - Connection is not available"));
		withPool.api(db, "GET /api/players", "GET /api/players", null);
		assertThat(discord.channelPosts()).singleElement().satisfies(p -> {
			assertThat(p.dm().text()).isEqualTo("🔴 심각 · api 에러");
			assertThat(p.dm().color()).isEqualTo(0xDC2626);
			assertThat(p.dm().body()).contains("DB 연결: 사용 중 10 / 전체 10 (최대 10) · 대기 4", "원인 위치");
		});
	}

	@Test
	void 십분에_10번_넘게_나면_한_단계_올림() {
		for (int i = 0; i < 11; i++) {
			alerter.web("PAGE", "같은 에러", "d1", "/", null, null, null);
		}
		clock.plus(Duration.ofMinutes(10));
		alerter.web("PAGE", "같은 에러", "d1", "/", null, null, null);
		assertThat(discord.channelPosts()).hasSize(2);
		assertThat(discord.channelPosts().get(0).dm().text()).isEqualTo("🟡 낮음 · 웹 화면 에러");
		assertThat(discord.channelPosts().get(1).dm().text()).isEqualTo("🟠 보통 · 웹 화면 에러");
		assertThat(discord.channelPosts().get(1).dm().footer()).isEqualTo("그동안 10번 더 (비회원 10번)");
	}

	@Test
	void 회원은_닉네임_역할_비회원은_방문자_표시() {
		UUID user = UUID.randomUUID();
		var named = new ErrorAlerter(discord, API, WEB, Runnable::run, clock, () -> null,
				id -> id.equals(user) ? "또치 (선수)" : null);
		named.web("PAGE", "에러 가", null, "/players/1", null, user, "a3f9");
		named.web("PAGE", "에러 나", null, "/players/1", null, null, "a3f9");
		named.web("PAGE", "에러 다", null, "/players/1", null, null, null);
		named.api(boom("터짐"), "GET /api/x", null, user);
		assertThat(discord.channelPosts()).hasSize(4);
		// 회원이면 방문자 표시는 안 붙임 (회원 정보와 연결 안 함)
		assertThat(discord.channelPosts().get(0).dm().body()).startsWith("`/players/1`\n회원: 또치 (선수) · `" + user + "`")
				.doesNotContain("a3f9");
		assertThat(discord.channelPosts().get(1).dm().body()).contains("\n비회원 · 방문자 `a3f9`");
		assertThat(discord.channelPosts().get(2).dm().body()).contains("\n비회원\n");
		assertThat(discord.channelPosts().get(3).dm().body()).startsWith("`GET /api/x`\n회원: 또치 (선수) · `");
	}

	@Test
	void DB_에러_때는_이름을_찾지_않음_예약_작업은_사람_줄_없음() {
		UUID user = UUID.randomUUID();
		var named = new ErrorAlerter(discord, API, WEB, Runnable::run, clock, () -> null, id -> {
			throw new AssertionError("DB 에러인데 이름을 찾음");
		});
		var db = new org.springframework.transaction.CannotCreateTransactionException("x",
				new java.sql.SQLTransientConnectionException("Connection is not available"));
		named.api(db, "GET /api/players", null, user);
		named.job(boom("작업"), "예약 작업");
		assertThat(discord.channelPosts()).hasSize(2);
		assertThat(discord.channelPosts().get(0).dm().body()).contains("\n회원 `" + user + "`");
		assertThat(discord.channelPosts().get(1).dm().body()).doesNotContain("회원");
	}

	@Test
	void 묶인_동안_겪은_사람_수() {
		UUID a = UUID.randomUUID();
		UUID b = UUID.randomUUID();
		alerter.web("PAGE", "같은 에러", "d2", "/", null, a, null); // 이 알림은 보냄
		alerter.web("PAGE", "같은 에러", "d2", "/", null, a, null);
		alerter.web("PAGE", "같은 에러", "d2", "/", null, b, null);
		alerter.web("PAGE", "같은 에러", "d2", "/", null, null, "a3f9");
		alerter.web("PAGE", "같은 에러", "d2", "/", null, null, "a3f9");
		alerter.web("PAGE", "같은 에러", "d2", "/", null, null, null);
		clock.plus(Duration.ofMinutes(10));
		alerter.web("PAGE", "같은 에러", "d2", "/", null, null, null);
		assertThat(discord.channelPosts()).hasSize(2);
		assertThat(discord.channelPosts().get(1).dm().footer())
				.isEqualTo("그동안 5번 더 (회원 2명 · 방문자 1명 · 비회원 1번)");
	}

	private static RuntimeException boom(String message) {
		return new IllegalStateException(message);
	}

}
