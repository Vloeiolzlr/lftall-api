package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.discord.DiscordClient;
import com.lftall.discord.FakeDiscordClient;
import com.lftall.discord.FakeDiscordClient.SentDm;

// 에러 → 디스코드 #api-에러 (#158): 500 은 알림 (같은 주소 모양은 한 번) · 404 는 안 함 · 예약 작업 실패도 알림
@SpringBootTest(properties = { "lftall.discord.api-error-channel-id=1579000000000000011",
		"lftall.discord.web-error-channel-id=1579000000000000012" })
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, ErrorAlertFlowTest.Boom.class })
class ErrorAlertFlowTest {

	static final String API = "1579000000000000011";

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
