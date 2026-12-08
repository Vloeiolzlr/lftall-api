package com.lftall.tournament;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.lftall.common.Codes.Game;
import com.lftall.common.text.RichText;
import com.lftall.discord.DiscordClient;
import com.lftall.discord.DiscordClient.Button;
import com.lftall.discord.DiscordClient.DiscordException;
import com.lftall.discord.DiscordClient.Dm;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 승인된 대회 → LFTALL 공식 디스코드 #새-대회 채널 (#146, 2026-12-02 결정). PostingAnnounceJob 과 같은 방식.
 * 1분마다 처음 승인된 지 하루 안 · 공개 · 취소 안 됨 · 신청 마감 전인 글을 승인 순으로 올리고 discord_posted_at 을 찍음.
 * 수정 · 다시 승인은 다시 올리지 않음 (first_approved_at 기준). 디스코드가 안 되면 그 차례는 멈추고 다음에 다시.
 * 채널 id(DISCORD_NEW_TOURNAMENT_CHANNEL_ID)가 비면 아무것도 안 함. 앱이 2개여도 ShedLock 으로 한쪽만
 */
@Component
public class TournamentAnnounceJob {

	private static final Logger log = LoggerFactory.getLogger(TournamentAnnounceJob.class);

	static final int BATCH = 10;

	/** 박스 왼쪽 색 띠 — 보라 (공고 파랑과 구분) */
	static final int COLOR = 0x8B5CF6;

	/** 디스코드 글은 한국 시간으로 적음 (API 응답은 UTC 그대로) */
	private static final ZoneId KST = ZoneId.of("Asia/Seoul");
	private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm");

	record Row(UUID id, String badge, String title, String game, String gameName, String hostName,
			Instant signupEndsAt, Instant startsAt, String prize, Instant approvedAt, String organizerName) {
	}

	private final JdbcTemplate jdbc;
	private final DiscordClient discord;
	private final String channelId;
	private final String webUrl;

	public TournamentAnnounceJob(JdbcTemplate jdbc, DiscordClient discord,
			@Value("${lftall.discord.new-tournament-channel-id:}") String channelId,
			@Value("${lftall.web-url:http://localhost:3000}") String webUrl) {
		this.jdbc = jdbc;
		this.discord = discord;
		this.channelId = channelId == null || channelId.isBlank() ? null : channelId.trim();
		this.webUrl = webUrl;
	}

	@Scheduled(initialDelayString = "PT1M", fixedDelayString = "${lftall.jobs.tournament-announce-interval:PT1M}")
	@SchedulerLock(name = "tournament-announce", lockAtMostFor = "PT5M")
	public void run() {
		int posted = announce();
		if (posted > 0) {
			log.info("새 대회 {}건을 디스코드 채널에 올렸습니다", posted);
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
				log.warn("새 대회 디스코드 채널 올리기 실패 (다음 차례에 다시): {}", e.getMessage());
				break;
			}
			jdbc.update("UPDATE tournaments SET discord_posted_at = now() WHERE id = ?", r.id());
			posted++;
		}
		return posted;
	}

	private List<Row> due() {
		return jdbc.query("""
				SELECT id, badge, title, game, game_name, host_name, signup_ends_at, starts_at, prize, first_approved_at,
				       organizer_name
				  FROM tournaments
				 WHERE discord_posted_at IS NULL AND first_approved_at IS NOT NULL
				   AND first_approved_at > now() - interval '1 day'
				   AND status = 'APPROVED' AND hidden_at IS NULL AND canceled_at IS NULL AND signup_ends_at > now()
				 ORDER BY first_approved_at
				 LIMIT ?""", (rs, i) -> new Row(rs.getObject("id", UUID.class), rs.getString("badge"),
				rs.getString("title"), rs.getString("game"), rs.getString("game_name"), rs.getString("host_name"),
				rs.getTimestamp("signup_ends_at").toInstant(),
				rs.getTimestamp("starts_at") == null ? null : rs.getTimestamp("starts_at").toInstant(),
				rs.getString("prize"), rs.getTimestamp("first_approved_at").toInstant(), rs.getString("organizer_name")),
				BATCH);
	}

	/**
	 * 박스 위 한 줄 = "새 대회 · 게임", 박스 = 대회 이름(누르면 사이트) · 주최 · 회원 등록(주최자 계정 글은 없음) · 주관(있으면) · 신청 마감 · 시작 · 상금,
	 * 버튼 = 대회 보기
	 */
	Dm message(Row r) {
		String link = webUrl + "/tournaments/" + r.id();
		String game = "ETC".equals(r.game()) ? r.gameName() : Game.valueOf(r.game()).label();
		var body = new StringBuilder();
		body.append("🏆 주최: ").append(r.hostName()).append("HOST".equals(r.badge()) ? "" : " · 회원 등록") // 주최자 계정 글은 배지 없음 (#169)
			.append('\n');
		if (r.organizerName() != null && !r.organizerName().isBlank()) { // 주관은 있을 때만 (#165)
			body.append("🤝 주관: ").append(r.organizerName()).append('\n');
		}
		body.append("🎮 ").append(game).append('\n');
		body.append("신청 마감: ").append(WHEN.format(r.signupEndsAt().atZone(KST))).append(" (KST)");
		if (r.startsAt() != null) {
			body.append('\n').append("대회 시작: ").append(WHEN.format(r.startsAt().atZone(KST))).append(" (KST)");
		}
		if (r.prize() != null && !r.prize().isBlank()) {
			body.append('\n').append("상금 · 보상: ").append(RichText.text(r.prize()));
		}
		String icon = webUrl.startsWith("https://") ? webUrl + "/brand/lftall-mark-512.png" : null;
		return new Dm("새 대회 · " + game, r.title(), body.toString(), COLOR, link, "LFTALL 새 대회", icon,
				r.approvedAt(), List.of(new Button("대회 보기", link)));
	}

}
