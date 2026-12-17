package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.lftall.discord.DiscordClient;
import com.lftall.discord.FakeDiscordClient;
import com.lftall.discord.FakeDiscordClient.SentDm;
import com.lftall.posting.PostingAnnounceJob;
import com.lftall.posting.PostingRepository;

import jakarta.servlet.http.Cookie;

// 새 공고 → 공식 디스코드 #새-공고 채널 (#96): 올림 · 두 번 안 올림 · 숨김 · 마감 · 하루 지난 공고 제외 · 연락처 없음
@SpringBootTest(properties = "lftall.discord.new-posting-channel-id=1560000000000000001")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PostingAnnounceTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	PostingRepository repo;

	@Autowired
	DiscordClient discord;

	@Autowired
	PostingAnnounceJob job;

	@Test
	void 새_공고는_한_번만_채널에_올림() throws Exception {
		Cookie org = signupOrg("announce-org@lftall.gg", "Announce Club");
		String deadline = LocalDate.now().plusDays(10).toString();
		String open = create(org, "공지채널 탱커 영입", deadline);
		String hidden = create(org, "공지채널 숨김 공고", deadline);
		String closed = create(org, "공지채널 마감 공고", deadline);
		String old = create(org, "공지채널 오래된 공고", deadline);
		jdbc.update("UPDATE postings SET hidden_at = now(), hidden_reason = 'x' WHERE id = ?::uuid", hidden);
		jdbc.update("UPDATE postings SET status = 'CLOSED', closed_at = now() WHERE id = ?::uuid", closed);
		jdbc.update("UPDATE postings SET created_at = now() - interval '2 days' WHERE id = ?::uuid", old);

		job.announce();
		List<SentDm> mine = posts("공지채널");
		assertThat(mine).hasSize(1);
		SentDm p = mine.get(0);
		assertThat(p.userId()).isEqualTo("1560000000000000001");
		assertThat(p.dm().text()).isEqualTo("새 공고 · Announce Club");
		assertThat(p.dm().title()).isEqualTo("공지채널 탱커 영입");
		assertThat(p.dm().body()).contains("Announce Club", "오버워치 2 · 선수 · 탱커", "정규 · 프로 · 한국",
				"요구 티어: 그랜드마스터", "마감: " + deadline)
				.doesNotContain("scout@", "overclock#");
		assertThat(p.dm().url()).endsWith("/postings/" + open);
		assertThat(p.dm().buttons()).singleElement().satisfies(b -> {
			assertThat(b.label()).isEqualTo("공고 보기");
			assertThat(b.url()).endsWith("/postings/" + open);
		});
		assertThat(jdbc.queryForObject("SELECT discord_posted_at IS NOT NULL FROM postings WHERE id = ?::uuid",
				Boolean.class, open)).isTrue();

		// 다시 돌려도 안 올림
		job.announce();
		assertThat(posts("공지채널")).hasSize(1);
	}

	@Test
	void 디스코드가_안_되면_다음_차례에_다시() throws Exception {
		Cookie org = signupOrg("announce-retry@lftall.gg", "Retry Club");
		String id = create(org, "재시도채널 힐러 영입", null);
		var failing = new PostingAnnounceJob(repo, discord, "1560000000000000500", "http://localhost:3000");
		failing.announce();
		assertThat(jdbc.queryForObject("SELECT discord_posted_at IS NULL FROM postings WHERE id = ?::uuid",
				Boolean.class, id)).isTrue();

		job.announce();
		assertThat(posts("재시도채널")).singleElement()
				.satisfies(p -> assertThat(p.dm().body()).contains("마감: 상시 모집"));
	}

	private List<SentDm> posts(String titlePrefix) {
		return ((FakeDiscordClient) discord).channelPosts().stream()
				.filter(p -> p.dm().title() != null && p.dm().title().startsWith(titlePrefix)).toList();
	}

	private String create(Cookie org, String title, String deadline) throws Exception {
		return JsonPath.read(mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"title":"%s","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"그랜드마스터",
						 "career":"무관","employmentType":"정규","region":"한국","deadline":"%s","always":%s,
						 "discord":"overclock#0001","email":"scout@overclock.gg","status":"OPEN",
						 "blocks":[{"id":1,"kind":"text","heading":"소개","body":"영입합니다.","items":[""]}]}
						""".formatted(title, deadline == null ? "" : deadline, deadline == null)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.postingId");
	}

	private Cookie signupOrg(String email, String orgName) throws Exception {
		Cookie c = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"ORG","orgName":"%s","gameTitles":["OW2"],"agreedToTerms":true}
				""".formatted(email, orgName)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
		TestOrgs.ready(jdbc, email);
		return c;
	}

}
