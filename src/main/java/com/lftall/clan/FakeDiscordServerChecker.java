package com.lftall.clan;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.lftall.clan.ClanDtos.DiscordServerCheck;

/**
 * 가짜 디스코드 확인 — 봇 없이 개발 · 테스트용. 서버 id(숫자 17~20자리)만 맞으면 통과.
 * 실패 화면을 보려면 id 끝자리로 고름 (프론트 목업 MOCK_DISCORD 와 같은 세 가지):
 * - …000 → 멤버 3명 (fewMembers)
 * - …999 → 초대한 사람이 관리자 아님 (notAdmin)
 * - 그 밖 → 통과 (pass)
 * 생성 시각은 디스코드 id(snowflake) 에서 진짜로 꺼냄 → 30일 안이면 isNew
 */
@Component
public class FakeDiscordServerChecker implements DiscordServerChecker {

	/** 디스코드 id 의 기준 시각 (2015-01-01T00:00:00Z) */
	private static final long DISCORD_EPOCH_MS = 1420070400000L;

	@Override
	public Optional<DiscordServerCheck> check(String serverId, UUID inviterUserId) {
		if (serverId == null || !serverId.matches("^\\d{17,20}$")) {
			return Optional.empty();
		}
		Instant createdAt;
		try {
			createdAt = createdAt(serverId);
		}
		catch (NumberFormatException e) { // 20자리인데 64비트를 넘는 값
			return Optional.empty();
		}
		boolean isNew = createdAt.isAfter(Instant.now().minus(Duration.ofDays(30)));
		int members = serverId.endsWith("000") ? 3 : 38;
		boolean admin = !serverId.endsWith("999");
		return Optional.of(new DiscordServerCheck(serverId, "Discord " + serverId.substring(serverId.length() - 4),
				members, createdAt, admin, true, isNew));
	}

	/** snowflake 앞쪽 42비트 = 기준 시각 뒤 밀리초 */
	static Instant createdAt(String serverId) {
		long id = Long.parseUnsignedLong(serverId);
		return Instant.ofEpochMilli((id >>> 22) + DISCORD_EPOCH_MS);
	}

}
