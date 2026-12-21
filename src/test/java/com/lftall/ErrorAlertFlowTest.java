package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.discord.DiscordClient;
import com.lftall.discord.FakeDiscordClient;
import com.lftall.discord.FakeDiscordClient.SentDm;

import jakarta.servlet.http.Cookie;

// 에러 → 디스코드 (#158): 500 은 #api-에러 (같은 주소 모양은 한 번) · 404 는 안 함 · 예약 작업 실패도 알림
// 웹 보고 POST /api/client-errors → #웹-에러 (로그인 없이, IP 당 10분 5건)
// 비회원 vid → 「비회원 · 방문자 xxxx」 (같은 vid 면 같은 4자리, vid 원문은 알림에 없음) (#ISSUE)
@SpringBootTest(properties = { "lftall.discord.api-error-channel-id=1579000000000000011",
		"lftall.discord.web-error-channel-id=1579000000000000012" })
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, ErrorAlertFlowTest.Boom.class })
class ErrorAlertFlowTest {

	static final String API = "1579000000000000011";
	static final String WEB = "1579000000000000012";

	/** 일부러 터지는 주소 (테스트에만 있음) */
	@TestConfiguration
	static class Boom {

		@Bean
		BoomController boomController() {
			return new BoomController();
		}

	}

	@RestController
	static class BoomController {

		@GetMapping("/api/test-boom/{id}")
		String boom(@PathVariable String id) {
			throw new IllegalStateException("테스트 폭발 " + id);
		}

	}

	@Autowired
	MockMvc mvc;

	@Autowired
	DiscordClient discord;

	@Autowired
	ThreadPoolTaskScheduler scheduler;

	@Test
	void 처리못한_500_은_api_채널에_한_번만() throws Exception {
		mvc.perform(get("/api/test-boom/1?secret=x")).andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
		mvc.perform(get("/api/test-boom/2")).andExpect(status().isInternalServerError());
		mvc.perform(get("/api/없는-주소")).andExpect(status().isNotFound());

		List<SentDm> mine = waitFor("테스트 폭발", 1);
		assertThat(mine).singleElement().satisfies(p -> {
			assertThat(p.userId()).isEqualTo(API);
			assertThat(p.dm().title()).isEqualTo("IllegalStateException: 테스트 폭발 1");
			assertThat(p.dm().body()).contains("`GET /api/test-boom/1`").doesNotContain("secret");
		});
		Thread.sleep(300);
		assertThat(posts("테스트 폭발")).hasSize(1);
		assertThat(posts("NOT_FOUND")).isEmpty();
	}

	@Test
	void 예약_작업이_실패하면_api_채널에() {
		scheduler.schedule(() -> {
			throw new IllegalArgumentException("작업 폭발");
		}, Instant.now());
		assertThat(waitFor("IllegalArgumentException: 작업 폭발", 1)).singleElement()
				.satisfies(p -> assertThat(p.dm().body()).startsWith("`예약 작업`"));
	}

	@Test
	void 웹_에러_보고는_웹_채널로_IP_당_5건까지() throws Exception {
		for (int i = 1; i <= 7; i++) {
			String json = """
					{"kind":"GLOBAL","message":"web boom %s","digest":null,"path":"/players/1?tab=x"}
					""".formatted((char) ('A' + i));
			mvc.perform(post("/api/client-errors").contentType(MediaType.APPLICATION_JSON).content(json)
					.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
					.with(r -> {
						r.setRemoteAddr("10.9.9.9");
						return r;
					}))
					.andExpect(status().isNoContent());
		}
		List<SentDm> mine = waitFor("web boom", 5);
		Thread.sleep(300);
		assertThat(posts("web boom")).hasSize(5);
		assertThat(mine.get(0)).satisfies(p -> {
			assertThat(p.userId()).isEqualTo(WEB);
			assertThat(p.dm().text()).isEqualTo("🟡 낮음 · 웹 화면 에러");
			assertThat(p.dm().body()).contains("`/players/1`", "global-error", "Chrome 131 / Windows").doesNotContain("tab=x");
		});
	}

	@Test
	void 비회원_웹_에러는_방문자_4자리() throws Exception {
		String vid = "0193f5a2-7c1e-7b3a-9d2e-5f6a7b8c9d0e";
		for (String m : List.of("guest boom A", "guest boom B")) {
			String json = """
					{"kind":"PAGE","message":"%s","digest":null,"path":"/","vid":"%s"}
					""".formatted(m, vid);
			mvc.perform(post("/api/client-errors").contentType(MediaType.APPLICATION_JSON).content(json).with(r -> {
				r.setRemoteAddr("10.9.9.8");
				return r;
			})).andExpect(status().isNoContent());
		}
		List<SentDm> mine = waitFor("guest boom", 2);
		assertThat(mine).hasSize(2);
		String first = mine.get(0).dm().body();
		assertThat(first).containsPattern("\n비회원 · 방문자 `[0-9a-f]{4}`").doesNotContain(vid);
		String tag = first.replaceAll("(?s).*방문자 `([0-9a-f]{4})`.*", "$1");
		assertThat(mine.get(1).dm().body()).contains("방문자 `" + tag + "`");
	}

	@Test
	void 회원_웹_에러는_닉네임_역할_방문자는_안_붙임() throws Exception {
		Cookie me = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"err-who@lftall.gg","password":"Passw0rd!23","role":"PLAYER","nickname":"ErrWho","agreedToTerms":true}
				""")).andExpect(status().isCreated()).andReturn().getResponse().getCookie("lftall_session");
		mvc.perform(post("/api/client-errors").contentType(MediaType.APPLICATION_JSON).cookie(me).content("""
				{"kind":"PAGE","message":"member boom","digest":null,"path":"/me","vid":"0193f5a2-7c1e-7b3a-9d2e-5f6a7b8c9d0f"}
				""").with(r -> {
			r.setRemoteAddr("10.9.9.7");
			return r;
		})).andExpect(status().isNoContent());
		assertThat(waitFor("member boom", 1)).singleElement().satisfies(p -> assertThat(p.dm().body())
				.contains("\n회원: ErrWho (선수) · `").doesNotContain("방문자", "err-who@"));
	}

	private List<SentDm> waitFor(String titlePart, int n) {
		for (int i = 0; i < 50 && posts(titlePart).size() < n; i++) {
			try {
				Thread.sleep(100);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		return posts(titlePart);
	}

	private List<SentDm> posts(String titlePart) {
		return ((FakeDiscordClient) discord).channelPosts().stream()
				.filter(p -> p.dm().title() != null && p.dm().title().contains(titlePart)).toList();
	}

}
