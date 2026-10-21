package com.lftall.discord;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ThreadLocalRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 가짜 디스코드 — 봇 토큰 없이 개발 · 테스트용. DM 은 보낸 척 기록만 (로그 + sent()).
 * - 승인 화면 없이 우리 콜백으로 바로 돌아감 (code = fake-…). 봇 초대는 ?serverId= 로 고른 서버
 * - 봇 내보내기 흉내: kick(서버) 뒤엔 그 서버를 못 찾음, 그 서버로 봇을 다시 초대하면 돌아옴 (7-13)
 * - 서버 확인 (프론트 목업 MOCK_DISCORD 와 같은 세 가지): id 끝 …000 → 멤버 3명, …999 → 초대한 사람이 관리자 아님, 그 밖 → 통과
 * - DM: 디스코드 id 끝이 …403 이면 "DM 막힘" (permanent), …500 이면 일시 실패
 */
public class FakeDiscordClient implements DiscordClient {

	private static final Logger log = LoggerFactory.getLogger(FakeDiscordClient.class);

	/** content = 글자로 바꾼 모양 (Dm.plainText), dm = 박스 · 버튼까지 (7-16) */
	public record SentDm(String userId, String content, Dm dm) {
	}

	private final Deque<SentDm> sent = new ConcurrentLinkedDeque<>();
	private final Deque<SentDm> channelPosts = new ConcurrentLinkedDeque<>();
	private final Deque<DiscordUser> nextUsers = new ConcurrentLinkedDeque<>();
	private final Deque<String> joined = new ConcurrentLinkedDeque<>();
	private final Set<String> kicked = ConcurrentHashMap.newKeySet();

	@Override
	public String authorizeUrl(String scope, String redirectUri, String state, String serverId) {
		var b = UriComponentsBuilder.fromUriString(redirectUri)
				.queryParam("code", "fake-" + ThreadLocalRandom.current().nextInt(1_000_000))
				.queryParam("state", state);
		if (serverId != null) {
			b.queryParam("guild_id", serverId);
			if (scope.contains("bot")) {
				kicked.remove(serverId); // 봇을 다시 넣음
			}
		}
		return b.encode().build().toUriString();
	}

	@Override
	public Token exchange(String code, String redirectUri) {
		if (code == null || !code.startsWith("fake-")) {
			throw new DiscordException("가짜 디스코드: 잘못된 code", true, null);
		}
		return new Token("token-" + code, null);
	}

	@Override
	public DiscordUser me(String accessToken) {
		DiscordUser next = nextUsers.pollFirst();
		if (next != null) {
			return next;
		}
		String id = String.valueOf(100_000_000_000_000_000L + ThreadLocalRandom.current().nextLong(800_000_000_000_000_000L));
		return new DiscordUser(id, "@fake_" + id.substring(id.length() - 4), "Fake " + id.substring(id.length() - 4));
	}

	@Override
	public void addToGuild(String guildId, String userId, String accessToken) {
		joined.add(guildId + "/" + userId);
	}

	@Override
	public void sendDm(String userId, Dm dm) {
		if (userId.endsWith("403")) {
			throw new DiscordException("가짜 디스코드: DM 막힘", true, null);
		}
		if (userId.endsWith("500")) {
			throw new DiscordException("가짜 디스코드: 일시 실패", false, null);
		}
		String content = dm.plainText();
		log.info("[가짜 DM → {}]\n{}", userId, content);
		sent.add(new SentDm(userId, content, dm));
	}

	/** 채널 글. 채널 id 끝이 …403 이면 "권한 없음" (permanent), …500 이면 일시 실패. userId 자리에 채널 id */
	@Override
	public void sendToChannel(String channelId, Dm message) {
		if (channelId.endsWith("403")) {
			throw new DiscordException("가짜 디스코드: 채널 권한 없음", true, null, 403);
		}
		if (channelId.endsWith("500")) {
			throw new DiscordException("가짜 디스코드: 일시 실패", false, null, 500);
		}
		String content = message.plainText();
		log.info("[가짜 채널 글 → {}]\n{}", channelId, content);
		channelPosts.add(new SentDm(channelId, content, message));
	}

	@Override
	public Optional<GuildSnapshot> guild(String guildId, String inviterUserId) {
		if (guildId == null || !guildId.matches("^\\d{17,20}$") || kicked.contains(guildId)) {
			return Optional.empty();
		}
		try {
			DiscordClient.createdAt(guildId);
		}
		catch (NumberFormatException e) { // 20자리인데 64비트를 넘는 값
			return Optional.empty();
		}
		int members = guildId.endsWith("000") ? 3 : 38;
		boolean admin = !guildId.endsWith("999");
		return Optional.of(new GuildSnapshot("Discord " + guildId.substring(guildId.length() - 4), members, admin,
				Instant.now()));
	}

	@Override
	public String createInvite(String guildId) {
		return "https://discord.gg/fake" + guildId.substring(Math.max(0, guildId.length() - 4));
	}

	// ─────────── 테스트용 ───────────

	/** 보낸 척한 DM (오래된 순) */
	public List<SentDm> sent() {
		return new ArrayList<>(sent);
	}

	/** 채널에 올린 척한 글 (오래된 순) */
	public List<SentDm> channelPosts() {
		return new ArrayList<>(channelPosts);
	}

	public List<SentDm> sentTo(String userId) {
		return sent.stream().filter(s -> s.userId().equals(userId)).toList();
	}

	/** 다음 me() 가 돌려줄 계정 */
	public void nextUser(DiscordUser user) {
		nextUsers.add(user);
	}

	/** 봇을 그 서버에서 내보낸 것처럼 */
	public void kick(String guildId) {
		kicked.add(guildId);
	}

	/** addToGuild 기록 ("서버id/회원id") */
	public List<String> joined() {
		return new ArrayList<>(joined);
	}

}
