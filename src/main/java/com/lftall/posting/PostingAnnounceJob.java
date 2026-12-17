package com.lftall.posting;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Region;
import com.lftall.discord.DiscordClient;
import com.lftall.discord.DiscordClient.Button;
import com.lftall.discord.DiscordClient.DiscordException;
import com.lftall.discord.DiscordClient.Dm;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 새 공고 → LFTALL 공식 디스코드 #새-공고 채널 (#96, 2026-10-21 결정: 구단 공고 전부).
 * 1분마다 아직 안 올린 모집 중 공고(숨김 아님, 등록 하루 안)를 오래된 순으로 올리고 discord_posted_at 을 찍음.
 * 디스코드가 안 되면(일시 실패 · 권한 없음) 그 차례는 멈추고 다음 차례에 다시 — 하루가 지나면 안 올림.
 * 채널 id(DISCORD_NEW_POSTING_CHANNEL_ID)가 비면 아무것도 안 함. 수정 · 마감은 다시 올리지 않음.
 * 앱이 2개(무중단 배포 중)여도 ShedLock 으로 한쪽만 돔.
 * 운영자가 대신 올린 공고(#110)도 똑같이 올리고, 구단 줄 아래에 "운영자 등록" 한 줄
 */
@Component
public class PostingAnnounceJob {

	private static final Logger log = LoggerFactory.getLogger(PostingAnnounceJob.class);

	static final int BATCH = 10;

	/** 박스 왼쪽 색 띠 — DM 의 공고 알림과 같은 파랑 */
	static final int COLOR = 0x3B82F6;

	record Row(UUID id, String title, String org, boolean verified, boolean managed, PostingKind kind, String game,
			String position, String requiredTier, String employmentType, String level, String region,
			LocalDate deadline, Instant createdAt) {
	}

	private final JdbcTemplate jdbc;
	private final DiscordClient discord;
	private final String channelId;
	private final String webUrl;

	public PostingAnnounceJob(JdbcTemplate jdbc, DiscordClient discord,
			@Value("${lftall.discord.new-posting-channel-id:}") String channelId,
			@Value("${lftall.web-url:http://localhost:3000}") String webUrl) {
		this.jdbc = jdbc;
		this.discord = discord;
		this.channelId = channelId == null || channelId.isBlank() ? null : channelId.trim();
		this.webUrl = webUrl;
	}

	@Scheduled(initialDelayString = "PT1M", fixedDelayString = "${lftall.jobs.posting-announce-interval:PT1M}")
	@SchedulerLock(name = "posting-announce", lockAtMostFor = "PT5M")
	public void run() {
		int posted = announce();
		if (posted > 0) {
			log.info("새 공고 {}건을 디스코드 채널에 올렸습니다", posted);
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
				log.warn("새 공고 디스코드 채널 올리기 실패 (다음 차례에 다시): {}", e.getMessage());
				break;
			}
			jdbc.update("UPDATE postings SET discord_posted_at = now() WHERE id = ?", r.id());
			posted++;
		}
		return posted;
	}

	private List<Row> due() {
		return jdbc.query("""
				SELECT p.id, p.title, o.name AS org, o.verified, o.managed, p.kind, p.game,
				       array_to_string(p.positions, ' · ') AS position, p.required_tier, p.employment_type, p.level, p.region, p.deadline, p.created_at
				  FROM postings p JOIN orgs o ON o.id = p.org_id
				 WHERE p.discord_posted_at IS NULL AND p.status = 'OPEN' AND p.hidden_at IS NULL
				   AND p.created_at > now() - interval '1 day'
				 ORDER BY p.created_at
				 LIMIT ?""", (rs, i) -> {
			Date d = rs.getDate("deadline");
			Timestamp at = rs.getTimestamp("created_at");
			return new Row(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("org"),
					rs.getBoolean("verified"), rs.getBoolean("managed"), PostingKind.valueOf(rs.getString("kind")), rs.getString("game"),
					rs.getString("position"), rs.getString("required_tier"), rs.getString("employment_type"),
					rs.getString("level"), rs.getString("region"), d == null ? null : d.toLocalDate(), at.toInstant());
		}, BATCH);
	}

	/**
	 * 박스 위 한 줄 = "새 공고 · 구단", 박스 = 공고 제목(누르면 사이트) · 구단 · 게임/선수·스태프/포지션 · 형태/프로·아마/지역 ·
	 * 요구 티어(경력) · 마감, 버튼 = 공고 보기. 연락처는 넣지 않음 (사이트에서 로그인한 사람만, BACKEND.md 4)
	 */
	Dm message(Row r) {
		String link = webUrl + "/postings/" + r.id();
		var body = new StringBuilder();
		body.append("🏢 ").append(r.org()).append(r.verified() ? " ✓ 인증 구단" : "").append('\n');
		if (r.managed()) {
			body.append("📝 운영자 등록 — 지원은 공고의 팀 링크로").append('\n');
		}
		body.append(Game.valueOf(r.game()).label()).append(" · ").append(r.kind() == PostingKind.STAFF ? "스태프" : "선수")
				.append(" · ").append(r.position()).append('\n');
		body.append(r.employmentType()).append(" · ").append("PRO".equals(r.level()) ? "프로" : "아마추어").append(" · ")
				.append(Region.valueOf(r.region()).label());
		if (r.requiredTier() != null && !r.requiredTier().isBlank()) {
			body.append('\n').append(r.kind() == PostingKind.STAFF ? "요구 경력: " : "요구 티어: ").append(r.requiredTier());
		}
		body.append('\n').append("마감: ").append(r.deadline() == null ? "상시 모집" : r.deadline().toString());
		// 디스코드는 인터넷에서 열리는 https 그림만 보여 줌 → 배포 뒤에만 로고
		String icon = webUrl.startsWith("https://") ? webUrl + "/brand/lftall-mark-512.png" : null;
		return new Dm("새 공고 · " + r.org(), r.title(), body.toString(), COLOR, link, "LFTALL 새 공고", icon,
				r.createdAt(), List.of(new Button("공고 보기", link)));
	}

}
