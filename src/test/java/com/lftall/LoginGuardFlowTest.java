package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.lftall.discord.DiscordClient;
import com.lftall.discord.FakeDiscordClient;
import com.lftall.discord.FakeDiscordClient.SentDm;
import com.lftall.ops.TrafficCounter;
import com.lftall.ops.TrafficSpikeJob;

// 로그인 시도 제한 (#235): 10분에 같은 이메일 10번 · 같은 IP 20번 틀리면 15분 429 TOO_MANY_LOGINS (맞는 비밀번호도)
// 없는 이메일도 같음 · 성공하면 이메일 횟수 지움 · 관리자 로그인 실패 · 요청 급증 → #보안-알림
// 테스트마다 다른 IP (setRemoteAddr) 로 서로 안 섞이게
@SpringBootTest(properties = { "lftall.discord.security-channel-id=1587000000000000035",
		"lftall.auth.login-limit.burst-alert=1000", "lftall.ops.spike-min-requests=50" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class LoginGuardFlowTest {

	static final String CHANNEL = "1587000000000000035";

	@Autowired
	MockMvc mvc;

	@Autowired
	DiscordClient discord;

	@Autowired
	TrafficCounter traffic;

	@Autowired
	TrafficSpikeJob spike;

	@Test
	void 같은_이메일_10번_틀리면_맞는_비밀번호도_429() throws Exception {
		signup("guard1@lftall.gg", "가드하나");
		for (int i = 0; i < 10; i++) {
			login("guard1@lftall.gg", "wrong-pass", "10.35.0." + i).andExpect(status().isUnauthorized())
					.andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
		}
		login("guard1@lftall.gg", "Passw0rd!23", "10.35.0.99").andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.code").value("TOO_MANY_LOGINS"));
		// 대소문자만 달라도 같은 이메일
		login("GUARD1@lftall.gg", "Passw0rd!23", "10.35.0.98").andExpect(status().isTooManyRequests());

		List<SentDm> mine = waitFor("gu***@lftall.gg 15분 차단", 1);
		assertThat(mine).singleElement().satisfies(p -> {
			assertThat(p.userId()).isEqualTo(CHANNEL);
			assertThat(p.dm().text()).isEqualTo("🟠 주의 · 로그인 차단");
			assertThat(p.dm().body()).contains("가입된 이메일: 예").doesNotContain("guard1@");
		});
	}

	@Test
	void 없는_이메일도_같은_횟수와_문구() throws Exception {
		for (int i = 0; i < 10; i++) {
			login("nobody35@lftall.gg", "wrong-pass", "10.35.1." + i).andExpect(status().isUnauthorized())
					.andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
		}
		login("nobody35@lftall.gg", "wrong-pass", "10.35.1.99").andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.code").value("TOO_MANY_LOGINS"));
		assertThat(waitFor("no***@lftall.gg 15분 차단", 1)).singleElement()
				.satisfies(p -> assertThat(p.dm().body()).contains("가입된 이메일: 아니오"));
	}

	@Test
	void 성공하면_이메일_횟수를_지움() throws Exception {
		signup("guard2@lftall.gg", "가드둘");
		for (int i = 0; i < 9; i++) {
			login("guard2@lftall.gg", "wrong-pass", "10.35.2.1").andExpect(status().isUnauthorized());
		}
		login("guard2@lftall.gg", "Passw0rd!23", "10.35.2.1").andExpect(status().isOk());
		for (int i = 0; i < 9; i++) {
			login("guard2@lftall.gg", "wrong-pass", "10.35.2.2").andExpect(status().isUnauthorized());
		}
		login("guard2@lftall.gg", "Passw0rd!23", "10.35.2.2").andExpect(status().isOk());
	}

	@Test
	void 같은_IP_20번_틀리면_다른_이메일도_429() throws Exception {
		for (int i = 0; i < 20; i++) {
			login("spray" + i + "@lftall.gg", "wrong-pass", "10.35.3.1").andExpect(status().isUnauthorized());
		}
		login("other35@lftall.gg", "wrong-pass", "10.35.3.1").andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.code").value("TOO_MANY_LOGINS"));
		login("other35@lftall.gg", "wrong-pass", "10.35.3.2").andExpect(status().isUnauthorized());
		assertThat(waitFor("IP `10.35.3.1` 15분 차단", 1)).hasSize(1);
	}

	@Test
	void 관리자_로그인_실패는_바로_알림_같은_IP_는_10분에_한_번() throws Exception {
		for (int i = 0; i < 3; i++) {
			mvc.perform(post("/api/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
					.content("{\"email\":\"boss35@lftall.gg\",\"password\":\"wrong-pass\"}").with(r -> {
						r.setRemoteAddr("10.35.4.1");
						return r;
					})).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
		}
		List<SentDm> mine = waitFor("관리자 로그인 비밀번호 틀림", 1);
		Thread.sleep(300);
		assertThat(waitFor("관리자 로그인 비밀번호 틀림", 1)).hasSize(1);
		assertThat(mine.get(0).dm().text()).isEqualTo("🔴 위험 · 관리자 로그인 실패");
		assertThat(mine.get(0).dm().body()).contains("`10.35.4.1`", "bo***@lftall.gg");
	}

	@Test
	void 요청이_평소보다_크게_늘면_알림() {
		Instant now = Instant.now();
		spike.check(now); // 처음은 기준만 잡음
		for (int i = 0; i < 60; i++) {
			traffic.record(now, "GET", "/api/players", i < 40 ? 404 : 200, 1);
		}
		assertThat(spike.check(now)).isTrue();
		assertThat(waitFor("10분 동안 요청", 1)).singleElement()
				.satisfies(p -> assertThat(p.dm().body()).contains("4xx"));
	}

	// ─────────── 도우미 ───────────

	private void signup(String email, String nickname) throws Exception {
		mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname))).andExpect(status().isCreated());
	}

	private ResultActions login(String email, String password, String ip) throws Exception {
		return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}").with(r -> {
					r.setRemoteAddr(ip);
					return r;
				}));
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
				.filter(p -> CHANNEL.equals(p.userId()) && p.dm().title() != null && p.dm().title().contains(titlePart))
				.toList();
	}

}
