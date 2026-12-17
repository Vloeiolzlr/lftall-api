package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import com.lftall.discord.DiscordClient;
import com.lftall.discord.FakeDiscordClient;
import com.lftall.discord.FakeDiscordClient.SentDm;
import com.lftall.site.NoticeAnnounceJob;
import com.lftall.site.NoticeRepository;

// 사이트 공지 → 공식 디스코드 #📣-공지 채널: 올림 · 두 번 안 올림 · 임시저장 · 예약 · 종료 · 하루 지난 공지 제외 · 실패하면 다시
@SpringBootTest(properties = "lftall.discord.notice-channel-id=1560000000000000002")
@Import(TestcontainersConfiguration.class)
class NoticeAnnounceTest {

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	NoticeRepository repo;

	@Autowired
	DiscordClient discord;

	@Autowired
	NoticeAnnounceJob job;

	@Test
	void 게시한_공지는_한_번만_채널에_올림() {
		String body = "점검 안내입니다.\n" + "가".repeat(400);
		UUID live = notice("채널공지 서버 점검", "MAINT", "PUBLISHED", "now()", "PLAYER", body);
		notice("채널공지 임시저장", "UPDATE", "DRAFT", "NULL", "ALL", "x");
		notice("채널공지 예약", "UPDATE", "SCHEDULED", "NULL", "ALL", "x");
		notice("채널공지 종료", "UPDATE", "ENDED", "now()", "ALL", "x");
		notice("채널공지 어제", "UPDATE", "PUBLISHED", "now() - interval '2 days'", "ALL", "x");

		job.announce();
		List<SentDm> mine = posts("채널공지");
		assertThat(mine).hasSize(1);
		SentDm p = mine.get(0);
		assertThat(p.userId()).isEqualTo("1560000000000000002");
		assertThat(p.dm().text()).isEqualTo("📣 공지 · 점검");
		assertThat(p.dm().title()).isEqualTo("채널공지 서버 점검");
		assertThat(p.dm().body()).startsWith("대상: 선수\n\n점검 안내입니다.").endsWith("…").doesNotContain("@everyone");
		assertThat(p.dm().body().length()).isLessThan(body.length());
		assertThat(p.dm().url()).endsWith("/notices/" + live);
		assertThat(p.dm().buttons()).singleElement().satisfies(b -> {
			assertThat(b.label()).isEqualTo("공지 보기");
			assertThat(b.url()).endsWith("/notices/" + live);
		});

		// 다시 돌려도 · 수정해도 안 올림
		jdbc.update("UPDATE notices SET title = '채널공지 서버 점검 (수정)' WHERE id = ?", live);
		job.announce();
		assertThat(posts("채널공지")).hasSize(1);
	}

	@Test
	void 디스코드가_안_되면_다음_차례에_다시() {
		UUID id = notice("재시도공지 업데이트", "UPDATE", "PUBLISHED", "now()", "ALL", "짧은 본문");
		var failing = new NoticeAnnounceJob(repo, discord, "1560000000000000500", "http://localhost:3000");
		failing.announce();
		assertThat(jdbc.queryForObject("SELECT discord_posted_at IS NULL FROM notices WHERE id = ?", Boolean.class, id))
				.isTrue();

		job.announce();
		assertThat(posts("재시도공지")).singleElement()
				.satisfies(p -> assertThat(p.dm().body()).isEqualTo("짧은 본문"));
	}

	private List<SentDm> posts(String titlePrefix) {
		return ((FakeDiscordClient) discord).channelPosts().stream()
				.filter(p -> p.dm().title() != null && p.dm().title().startsWith(titlePrefix)).toList();
	}

	private UUID notice(String title, String kind, String status, String publishedAt, String audience, String body) {
		return jdbc.queryForObject("""
				INSERT INTO notices (kind, title, body, status, audience, published_at)
				VALUES (?, ?, ?, ?, ?, %s) RETURNING id""".formatted(publishedAt), UUID.class, kind, title, body, status,
				audience);
	}

}
