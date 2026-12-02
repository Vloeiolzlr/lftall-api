package com.lftall.site;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.lftall.discord.DiscordClient;
import com.lftall.discord.DiscordClient.Button;
import com.lftall.discord.DiscordClient.DiscordException;
import com.lftall.discord.DiscordClient.Dm;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 사이트 공지 → LFTALL 공식 디스코드 #📣-공지 채널 (2026-10-22 결정: 게시하는 공지 전부 · 종류 · 대상 상관없이).
 * 1분마다 아직 안 올린 게시 중 공지(게시 하루 안)를 오래된 순으로 올리고 discord_posted_at 을 찍음.
 * 예약 공지는 시작 시각에 게시되면 올라감. 수정은 다시 올리지 않음. @everyone 없음.
 * 디스코드가 안 되면 그 차례는 멈추고 다음 차례에 다시. 채널 id(DISCORD_NOTICE_CHANNEL_ID)가 비면 아무것도 안 함.
 * 앱이 2개(무중단 배포 중)여도 ShedLock 으로 한쪽만 돔 — PostingAnnounceJob 과 같은 방식
 */
@Component
public class NoticeAnnounceJob {

	private static final Logger log = LoggerFactory.getLogger(NoticeAnnounceJob.class);

	static final int BATCH = 10;

	/** 본문 앞부분 글자 수 */
	static final int PREVIEW = 300;

	/** 박스 왼쪽 색 띠 — DM 의 공지 알림과 같은 회색 */
	static final int COLOR = 0x9CA3AF;

	private static final Map<String, String> KINDS = Map.of("MAINT", "점검", "UPDATE", "업데이트", "POLICY", "정책 변경",
			"EVENT", "이벤트");

	private static final Map<String, String> AUDIENCES = Map.of("PLAYER", "선수", "ORG", "구단", "HOST", "주최자");

	record Row(UUID id, String kind, String title, String body, String audience, Instant publishedAt) {
	}

	private final JdbcTemplate jdbc;
	private final DiscordClient discord;
	private final String channelId;
	private final String webUrl;

	public NoticeAnnounceJob(JdbcTemplate jdbc, DiscordClient discord,
			@Value("${lftall.discord.notice-channel-id:}") String channelId,
			@Value("${lftall.web-url:http://localhost:3000}") String webUrl) {
		this.jdbc = jdbc;
		this.discord = discord;
		this.channelId = channelId == null || channelId.isBlank() ? null : channelId.trim();
		this.webUrl = webUrl;
	}

	@Scheduled(initialDelayString = "PT1M", fixedDelayString = "${lftall.jobs.notice-announce-interval:PT1M}")
	@SchedulerLock(name = "notice-announce", lockAtMostFor = "PT5M")
	public void run() {
		int posted = announce();
		if (posted > 0) {
			log.info("공지 {}건을 디스코드 채널에 올렸습니다", posted);
		}
	}

	/** 올린 건수 (테스트에서도 부름) */
	public int announce() {
		if (channelId == null) {
			return 0;
		}
		int posted = 0;
		for (Row r : due()) {
			try {
				discord.sendToChannel(channelId, message(r));
			}
			catch (DiscordException e) {
				log.warn("공지 디스코드 채널 올리기 실패 (다음 차례에 다시): {}", e.getMessage());
				break;
			}
			jdbc.update("UPDATE notices SET discord_posted_at = now() WHERE id = ?", r.id());
			posted++;
		}
		return posted;
	}

	private List<Row> due() {
		return jdbc.query("""
				SELECT id, kind, title, body, audience, published_at FROM notices
				 WHERE discord_posted_at IS NULL AND status = 'PUBLISHED'
				   AND published_at > now() - interval '1 day'
				 ORDER BY published_at
				 LIMIT ?""", (rs, i) -> {
			Timestamp at = rs.getTimestamp("published_at");
			return new Row(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("title"),
					rs.getString("body"), rs.getString("audience"), at.toInstant());
		}, BATCH);
	}

	/**
	 * 박스 위 한 줄 = "📣 공지 · 종류", 박스 = 제목(누르면 사이트) · 대상(전체가 아닐 때) · 본문 앞 300자, 버튼 = 공지 보기
	 */
	Dm message(Row r) {
		String link = webUrl + "/notices/" + r.id();
		String kind = KINDS.getOrDefault(r.kind(), "공지");
		var body = new StringBuilder();
		String audience = AUDIENCES.get(r.audience());
		if (audience != null) {
			body.append("대상: ").append(audience).append("\n\n");
		}
		String text = r.body() == null ? "" : r.body().strip();
		body.append(text.length() > PREVIEW ? text.substring(0, PREVIEW).stripTrailing() + "…" : text);
		// 디스코드는 인터넷에서 열리는 https 그림만 보여 줌 → 배포 뒤에만 로고
		String icon = webUrl.startsWith("https://") ? webUrl + "/brand/lftall-mark-512.png" : null;
		return new Dm("📣 공지 · " + kind, r.title(), body.toString().strip(), COLOR, link, "LFTALL 공지", icon,
				r.publishedAt(), List.of(new Button("공지 보기", link)));
	}

}
