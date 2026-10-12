package com.lftall.clan;

import java.util.Optional;
import java.util.UUID;

import com.lftall.clan.ClanDtos.DiscordServerCheck;

/**
 * 디스코드 서버 확인 (봇). 클랜 등록 화면 · POST /api/clans 가 같이 씀.
 * 지금은 FakeDiscordServerChecker 하나뿐 — 진짜 봇(JDA) · 봇 초대 콜백은 알림 단계에서 붙임 (2026-10-12 결정, #17)
 */
public interface DiscordServerChecker {

	/** 디스코드 서버 최소 멤버 수 (봇 제외) — 프론트 CLAN_MIN_MEMBERS 와 같은 값 */
	int MIN_MEMBERS = 5;

	/** inviterUserId 가 serverId 서버에 봇을 초대했다고 보고 서버 정보 · 조건을 확인. 봇이 없는 서버면 빈 값 */
	Optional<DiscordServerCheck> check(String serverId, UUID inviterUserId);

}
