package com.lftall.discord;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 봇 토큰(DISCORD_BOT_TOKEN)이 있으면 진짜 디스코드, 없으면 가짜.
 * 로그인 키(client-id · secret)는 구글 · 디스코드 로그인과 같은 값을 씀 (application.yaml)
 */
@Configuration
public class DiscordConfig {

	@Bean
	DiscordClient discordClient(@Value("${lftall.discord.bot-token:}") String botToken,
			@Value("${spring.security.oauth2.client.registration.discord.client-id}") String clientId,
			@Value("${spring.security.oauth2.client.registration.discord.client-secret}") String clientSecret) {
		if (botToken == null || botToken.isBlank()) {
			LoggerFactory.getLogger(DiscordConfig.class).info("DISCORD_BOT_TOKEN 이 없어서 가짜 디스코드를 씁니다 (DM 은 로그로만)");
			return new FakeDiscordClient();
		}
		return new RestDiscordClient(botToken.trim(), clientId, clientSecret);
	}

}
