package com.lftall.discord;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 디스코드와 주고받는 일 전부 (2026-10-12 결정, #35). 라이브러리(JDA) 없이 REST 로 — 상시 접속이 없어 봇은 늘 오프라인으로 보임.
 * DISCORD_BOT_TOKEN 이 있으면 RestDiscordClient, 없으면 FakeDiscordClient (로컬 · 테스트)
 */
public interface DiscordClient {

	/**
	 * 디스코드 승인 화면 주소. scope 예: "identify guilds.join" · "bot identify". fake 면 우리 콜백으로 바로.
	 * serverId 를 주면 봇 초대 화면에서 그 서버를 미리 골라 둠 (가짜는 그 서버로 바로 초대, 7-13)
	 */
	String authorizeUrl(String scope, String redirectUri, String state, String serverId);

	/** 승인 코드 → 회원 토큰 (봇 초대면 guildId 도 옴) */
	Token exchange(String code, String redirectUri);

	/** 토큰 주인의 디스코드 계정 */
	DiscordUser me(String accessToken);

	/** 회원을 서버에 넣기 (guilds.join 권한 토큰). 이미 있으면 그대로 */
	void addToGuild(String guildId, String userId, String accessToken);

	/** 봇 DM (박스 + 링크 버튼, 7-16). 상대가 DM 을 막았거나 같은 서버가 없으면 permanent 예외 */
	void sendDm(String userId, Dm dm);

	/** 봇이 서버 채널에 글 올리기 (#새-공고, #96). 박스 · 버튼은 DM 과 같은 모양. 채널이 없거나 권한이 없으면 permanent 예외 */
	void sendToChannel(String channelId, Dm message);

	/** 글자만 보내는 DM */
	default void sendDm(String userId, String content) {
		sendDm(userId, Dm.plain(content));
	}

	/** 봇이 들어가 있는 서버 정보. 봇이 없는 서버면 빈 값 */
	Optional<GuildSnapshot> guild(String guildId, String inviterUserId);

	/** 7일 · 1회용 초대 링크 (https://discord.gg/…) */
	String createInvite(String guildId);

	/**
	 * DM 한 통 (7-16). text = 박스 위 한 줄 (휴대폰 알림에 보임). 박스 = title · body · color(0xRRGGBB) · footer · at,
	 * url = 제목을 누르면 갈 곳, iconUrl = footer 앞 로고 (https 주소만), buttons = 링크 버튼 (최대 5개).
	 * title 이 null 이면 박스 없이 text 만
	 */
	record Dm(String text, String title, String body, int color, String url, String footer, String iconUrl,
			Instant at, List<Button> buttons) {

		public static Dm plain(String text) {
			return new Dm(text, null, null, 0, null, null, null, null, List.of());
		}

		/** 박스 · 버튼을 못 쓸 때 보낼 글자 (7-15 까지의 DM 모양) */
		public String plainText() {
			if (title == null) {
				return text;
			}
			var s = new StringBuilder("**").append(title).append("**");
			if (body != null && !body.isBlank()) {
				s.append('\n').append(body);
			}
			for (Button b : buttons) {
				s.append('\n').append(b.label()).append(" → ").append(b.url());
			}
			return s.toString();
		}

	}

	/** 링크 버튼 — 누르면 그 주소로 (봇이 상시 접속하지 않아도 됨) */
	record Button(String label, String url) {
	}

	record Token(String accessToken, String guildId) {
	}

	/** handle = @이름 (옛 아이디는 이름#1234), name = 보이는 이름 */
	record DiscordUser(String id, String handle, String name) {
	}

	/** humanMembers = 봇 뺀 멤버 수, lastActivityAt = 채널들의 마지막 메시지 시각 중 가장 최근 (없으면 null) */
	record GuildSnapshot(String name, int humanMembers, boolean inviterIsAdmin, Instant lastActivityAt) {
	}

	/** 디스코드 쪽 실패. permanent = 다시 해도 안 됨 (DM 막힘 · 없는 서버 등) */
	class DiscordException extends RuntimeException {

		private final boolean permanent;

		/** 디스코드가 돌려준 HTTP 상태 (응답이 없었으면 0) */
		private final int status;

		public DiscordException(String message, boolean permanent, Throwable cause) {
			this(message, permanent, cause, 0);
		}

		public DiscordException(String message, boolean permanent, Throwable cause, int status) {
			super(message, cause);
			this.permanent = permanent;
			this.status = status;
		}

		public boolean permanent() {
			return permanent;
		}

		public int status() {
			return status;
		}

	}

	/** 디스코드 id(snowflake) → 만든 시각 (앞쪽 42비트 = 2015-01-01 뒤 밀리초) */
	static Instant createdAt(String snowflake) {
		long id = Long.parseUnsignedLong(snowflake);
		return Instant.ofEpochMilli((id >>> 22) + 1420070400000L);
	}

}
