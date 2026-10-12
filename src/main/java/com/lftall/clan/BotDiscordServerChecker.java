package com.lftall.clan;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.lftall.clan.ClanDtos.DiscordServerCheck;
import com.lftall.discord.DiscordClient;
import com.lftall.discord.DiscordLinkRepository;

/**
 * 봇으로 디스코드 서버 확인 (#35 에서 FakeDiscordServerChecker 대신). 봇 토큰이 없으면 가짜 디스코드가 같은 세 가지 결과를 냄
 * (…000 멤버 3명 · …999 관리자 아님 · 그 밖 통과).
 * - 초대한 사람 = 이 회원이 그 서버에 봇을 초대할 때 받은 디스코드 id, 없으면 연결된 디스코드
 * - 관리자 = 서버 주인이거나 관리자 · 서버 관리 권한, 최근 활동 = 7일 안에 어느 채널이든 메시지, isNew = 서버가 30일 안에 생김
 */
@Component
public class BotDiscordServerChecker implements DiscordServerChecker {

	private final DiscordClient discord;
	private final DiscordLinkRepository links;

	public BotDiscordServerChecker(DiscordClient discord, DiscordLinkRepository links) {
		this.discord = discord;
		this.links = links;
	}

	@Override
	public Optional<DiscordServerCheck> check(String serverId, UUID inviterUserId) {
		if (serverId == null || !serverId.matches("^\\d{17,20}$")) {
			return Optional.empty();
		}
		Instant createdAt;
		try {
			createdAt = DiscordClient.createdAt(serverId);
		}
		catch (NumberFormatException e) { // 20자리인데 64비트를 넘는 값
			return Optional.empty();
		}
		String inviter = links.inviterDiscordId(inviterUserId, serverId).orElse(null);
		Instant now = Instant.now();
		return discord.guild(serverId, inviter).map(g -> new DiscordServerCheck(serverId, g.name(), g.humanMembers(),
				createdAt, g.inviterIsAdmin(),
				g.lastActivityAt() != null && g.lastActivityAt().isAfter(now.minus(Duration.ofDays(7))),
				createdAt.isAfter(now.minus(Duration.ofDays(30)))));
	}

}
