package com.lftall.discord;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import tools.jackson.databind.JsonNode;

/**
 * 진짜 디스코드 REST API (v10). 봇 요청은 "Bot 토큰", 회원 요청은 "Bearer 회원 토큰".
 * 실패: 400 · 403 · 404 (DM 막힘 · 없는 서버 등) = permanent, 429 · 5xx · 연결 실패 = 다시 해 볼 만함
 */
public class RestDiscordClient implements DiscordClient {

	private static final Logger log = LoggerFactory.getLogger(RestDiscordClient.class);

	static final String API = "https://discord.com/api/v10";
	static final String AUTHORIZE = "https://discord.com/oauth2/authorize";
	/** 봇 초대 권한: 채널 보기(1024) + 초대 링크 만들기(1) */
	static final String BOT_PERMISSIONS = "1025";
	/** 관리자(8) · 서버 관리(32) */
	private static final long ADMIN_BITS = 0x8L | 0x20L;
	/** 메시지 채널 종류: 글 채널 0 · 공지 5 · 포럼 15 */
	private static final java.util.Set<Integer> MESSAGE_CHANNELS = java.util.Set.of(0, 5, 15);

	private final RestClient http;
	private final String botToken;
	private final String clientId;
	private final String clientSecret;

	public RestDiscordClient(String botToken, String clientId, String clientSecret) {
		var factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(Duration.ofSeconds(5));
		factory.setReadTimeout(Duration.ofSeconds(10));
		this.http = RestClient.builder().baseUrl(API).requestFactory(factory).build();
		this.botToken = botToken;
		this.clientId = clientId;
		this.clientSecret = clientSecret;
	}

	@Override
	public String authorizeUrl(String scope, String redirectUri, String state, String serverId) {
		var b = UriComponentsBuilder.fromUriString(AUTHORIZE)
				.queryParam("client_id", clientId)
				.queryParam("response_type", "code")
				.queryParam("scope", scope)
				.queryParam("redirect_uri", redirectUri)
				.queryParam("state", state);
		if (scope.contains("bot")) {
			b.queryParam("permissions", BOT_PERMISSIONS).queryParam("integration_type", 0);
			if (serverId != null) { // 다시 초대 — 클랜 서버만 고를 수 있게
				b.queryParam("guild_id", serverId).queryParam("disable_guild_select", true);
			}
		}
		return b.encode().build().toUriString();
	}

	@Override
	public Token exchange(String code, String redirectUri) {
		var form = new LinkedMultiValueMap<String, String>();
		form.add("grant_type", "authorization_code");
		form.add("code", code);
		form.add("redirect_uri", redirectUri);
		JsonNode res = call(() -> http.post().uri("/oauth2/token")
				.headers(h -> h.setBasicAuth(clientId, clientSecret))
				.contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.body(form).retrieve().body(JsonNode.class));
		JsonNode guild = res.get("guild");
		return new Token(str(res, "access_token"), guild == null ? null : str(guild, "id"));
	}

	@Override
	public DiscordUser me(String accessToken) {
		JsonNode u = call(() -> http.get().uri("/users/@me")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).retrieve().body(JsonNode.class));
		// 새 아이디는 discriminator 가 "0" → @이름, 옛 아이디는 이름#1234 (로그인과 같은 규칙)
		String username = str(u, "username");
		String disc = str(u, "discriminator");
		String handle = disc == null || "0".equals(disc) ? "@" + username : username + "#" + disc;
		String name = str(u, "global_name");
		return new DiscordUser(str(u, "id"), handle, name == null ? username : name);
	}

	@Override
	public void addToGuild(String guildId, String userId, String accessToken) {
		call(() -> http.put().uri("/guilds/{g}/members/{u}", guildId, userId)
				.header(HttpHeaders.AUTHORIZATION, bot())
				.contentType(MediaType.APPLICATION_JSON)
				.body(Map.of("access_token", accessToken)).retrieve().toBodilessEntity());
	}

	/** 박스 · 버튼을 디스코드가 거절하면(400, 예: localhost 주소) 글자로 한 번 더 */
	@Override
	public void sendDm(String userId, Dm dm) {
		JsonNode channel = call(() -> http.post().uri("/users/@me/channels")
				.header(HttpHeaders.AUTHORIZATION, bot())
				.contentType(MediaType.APPLICATION_JSON)
				.body(Map.of("recipient_id", userId)).retrieve().body(JsonNode.class));
		sendToChannel(str(channel, "id"), dm);
	}

	/** 박스 · 버튼을 디스코드가 거절하면(400, 예: localhost 주소) 글자로 한 번 더 */
	@Override
	public void sendToChannel(String channelId, Dm dm) {
		if (dm.title() == null) {
			post(channelId, message(dm.text()));
			return;
		}
		try {
			post(channelId, rich(dm));
		}
		catch (DiscordException e) {
			if (e.status() != 400) {
				throw e;
			}
			log.info("박스 거절 → 글자로: {}", e.getMessage());
			post(channelId, message(dm.plainText()));
		}
	}

	private void post(String channelId, Map<String, Object> body) {
		call(() -> http.post().uri("/channels/{c}/messages", channelId)
				.header(HttpHeaders.AUTHORIZATION, bot())
				.contentType(MediaType.APPLICATION_JSON)
				.body(body).retrieve().toBodilessEntity());
	}

	/** 글자 메시지. 멘션(@everyone 등)은 울리지 않게 */
	private static Map<String, Object> message(String text) {
		var body = new LinkedHashMap<String, Object>();
		body.put("content", cut(text, 2000)); // 디스코드 한도 2000자
		body.put("allowed_mentions", Map.of("parse", List.of()));
		return body;
	}

	/** 글자 한 줄 + 박스(embed) + 링크 버튼 줄 (한도: 제목 256 · 본문 4096 · footer 2048 · 버튼 글자 80) */
	private static Map<String, Object> rich(Dm dm) {
		var embed = new LinkedHashMap<String, Object>();
		embed.put("title", cut(dm.title(), 256));
		if (dm.url() != null) {
			embed.put("url", dm.url());
		}
		if (dm.body() != null && !dm.body().isBlank()) {
			embed.put("description", cut(dm.body(), 4096));
		}
		embed.put("color", dm.color());
		if (dm.footer() != null) {
			var footer = new LinkedHashMap<String, Object>();
			footer.put("text", cut(dm.footer(), 2048));
			if (dm.iconUrl() != null) {
				footer.put("icon_url", dm.iconUrl());
			}
			embed.put("footer", footer);
		}
		if (dm.at() != null) {
			embed.put("timestamp", dm.at().toString()); // 디스코드가 받는 사람 시간대로 보여 줌
		}
		Map<String, Object> body = message(dm.text());
		body.put("embeds", List.of(embed));
		if (!dm.buttons().isEmpty()) {
			List<Map<String, Object>> buttons = dm.buttons().stream().limit(5)
					.map(b -> Map.<String, Object>of("type", 2, "style", 5, "label", cut(b.label(), 80), "url", b.url()))
					.toList();
			body.put("components", List.of(Map.of("type", 1, "components", buttons))); // 1 = 버튼 줄, 2 = 버튼, 5 = 링크
		}
		return body;
	}

	private static String cut(String text, int max) {
		return text.length() > max ? text.substring(0, max - 1) + "…" : text;
	}

	@Override
	public Optional<GuildSnapshot> guild(String guildId, String inviterUserId) {
		JsonNode g;
		try {
			g = call(() -> http.get().uri("/guilds/{g}", guildId)
					.header(HttpHeaders.AUTHORIZATION, bot()).retrieve().body(JsonNode.class));
		}
		catch (DiscordException e) {
			if (e.permanent()) {
				return Optional.empty(); // 봇이 없는 서버 · 없는 서버
			}
			throw e;
		}
		// 멤버 수 (봇 제외) — "Server Members Intent" 를 켜 둬야 받을 수 있음. 1000명이 넘으면 1000으로 셈 (조건은 5명)
		JsonNode members = call(() -> http.get().uri("/guilds/{g}/members?limit=1000", guildId)
				.header(HttpHeaders.AUTHORIZATION, bot()).retrieve().body(JsonNode.class));
		int humans = 0;
		for (JsonNode m : members) {
			JsonNode user = m.get("user");
			if (user == null || !user.path("bot").asBoolean(false)) {
				humans++;
			}
		}
		return Optional.of(new GuildSnapshot(str(g, "name"), humans, isAdmin(g, guildId, inviterUserId),
				lastActivity(guildId)));
	}

	@Override
	public String createInvite(String guildId) {
		JsonNode g = call(() -> http.get().uri("/guilds/{g}", guildId)
				.header(HttpHeaders.AUTHORIZATION, bot()).retrieve().body(JsonNode.class));
		String channelId = str(g, "system_channel_id");
		if (channelId == null) { // 시스템 채널이 없으면 맨 위 글 채널
			JsonNode channels = channels(guildId);
			int best = Integer.MAX_VALUE;
			for (JsonNode c : channels) {
				if (c.path("type").asInt(-1) == 0 && c.path("position").asInt(0) < best) {
					best = c.path("position").asInt(0);
					channelId = str(c, "id");
				}
			}
		}
		if (channelId == null) {
			throw new DiscordException("초대 링크를 만들 채널이 없어요", true, null);
		}
		String cid = channelId;
		JsonNode invite = call(() -> http.post().uri("/channels/{c}/invites", cid)
				.header(HttpHeaders.AUTHORIZATION, bot())
				.contentType(MediaType.APPLICATION_JSON)
				.body(Map.of("max_age", 604800, "max_uses", 1, "unique", true)).retrieve().body(JsonNode.class));
		return "https://discord.gg/" + str(invite, "code");
	}

	// ─────────── 안쪽 ───────────

	/** 서버 주인이거나, @everyone + 가진 역할 권한에 관리자 · 서버 관리가 있음 */
	private boolean isAdmin(JsonNode guild, String guildId, String inviterUserId) {
		if (inviterUserId == null) {
			return false;
		}
		if (inviterUserId.equals(str(guild, "owner_id"))) {
			return true;
		}
		JsonNode member;
		try {
			member = call(() -> http.get().uri("/guilds/{g}/members/{u}", guildId, inviterUserId)
					.header(HttpHeaders.AUTHORIZATION, bot()).retrieve().body(JsonNode.class));
		}
		catch (DiscordException e) {
			if (e.permanent()) {
				return false; // 이 서버 멤버가 아님
			}
			throw e;
		}
		var mine = new java.util.HashSet<String>();
		mine.add(guildId); // @everyone 역할 id = 서버 id
		member.path("roles").forEach(r -> mine.add(r.asString()));
		long perms = 0;
		for (JsonNode role : guild.path("roles")) {
			if (mine.contains(str(role, "id"))) {
				perms |= Long.parseLong(role.path("permissions").asString("0"));
			}
		}
		return (perms & ADMIN_BITS) != 0;
	}

	/** 메시지 채널들의 last_message_id(snowflake) 중 가장 최근 시각 — 메시지 내용은 안 읽음 */
	private Instant lastActivity(String guildId) {
		Instant last = null;
		for (JsonNode c : channels(guildId)) {
			String id = str(c, "last_message_id");
			if (id != null && MESSAGE_CHANNELS.contains(c.path("type").asInt(-1))) {
				Instant at = DiscordClient.createdAt(id);
				if (last == null || at.isAfter(last)) {
					last = at;
				}
			}
		}
		return last;
	}

	private JsonNode channels(String guildId) {
		return call(() -> http.get().uri("/guilds/{g}/channels", guildId)
				.header(HttpHeaders.AUTHORIZATION, bot()).retrieve().body(JsonNode.class));
	}

	private String bot() {
		return "Bot " + botToken;
	}

	private static <T> T call(Supplier<T> request) {
		try {
			return request.get();
		}
		catch (HttpClientErrorException.TooManyRequests e) {
			throw new DiscordException("디스코드 요청 한도 (429)", false, e, 429);
		}
		catch (RestClientResponseException e) {
			int s = e.getStatusCode().value();
			throw new DiscordException("디스코드 " + s + ": " + e.getResponseBodyAsString(), s >= 400 && s < 500, e, s);
		}
		catch (RestClientException e) {
			throw new DiscordException("디스코드 연결 실패: " + e.getMessage(), false, e);
		}
	}

	private static String str(JsonNode node, String field) {
		JsonNode v = node == null ? null : node.get(field);
		return v == null || v.isNull() ? null : v.asString();
	}

}
