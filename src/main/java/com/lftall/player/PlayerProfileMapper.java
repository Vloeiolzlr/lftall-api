package com.lftall.player;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.character.CharacterController.GameCharacter;
import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Region;
import com.lftall.common.error.ApiException;
import com.lftall.player.PlayerDtos.PlayerProfile;
import com.lftall.player.PlayerRepository.PlayerData;

/**
 * PlayerData → PlayerProfile (화면 모양). discord(연결한 디스코드 아이디): 비로그인 → 뺌 · 로그인 → 영입 제안 받기가 켜졌을 때만 · 본인 → 항상.
 * 대신 등록 프로필의 연락처(contact)도 같은 규칙
 */
@Component
class PlayerProfileMapper {

	private final PlayerRepository players;
	private final PlayerCharacters chars;

	PlayerProfileMapper(PlayerRepository players, PlayerCharacters chars) {
		this.players = players;
		this.chars = chars;
	}

	PlayerProfile toProfile(PlayerData p, AuthSession viewer, boolean owner) {
		boolean canSeeContact = owner || (viewer != null && p.openToOffers);
		String discord = null;
		if (canSeeContact && p.userId != null) {
			discord = players.discordHandle(p.userId).orElse(null);
		}
		List<GameCharacter> picked = PlayerCharacters.resolve(p, p.game == null || p.characters == null || p.characters.isEmpty()
				? Map.of() : chars.characterMap(p.game, p.characters));
		return new PlayerProfile(p.id.toString(), p.nickname, p.realName, p.birthYear,
				p.game == null ? null : Game.valueOf(p.game).label(), p.roles,
				p.position, p.subPositions, p.currentTier, p.tierDivision, p.rankPoints, p.rankServer, p.subTiers,
				p.staffPosition, p.staffCareer, p.staffNote, PlayerCharacters.picksText(p, picked), picked, p.peakTier,
				p.level, p.region == null ? null : Region.valueOf(p.region).label(), p.career, p.bio,
				p.teamHistory, p.awards, p.links, p.avatarUrl, p.highlightThumbUrl,
				p.openToOffers, discord, p.views, p.updatedAt,
				p.firstSavedAt == null ? Boolean.TRUE : null,
				p.userId == null ? null : players.clanBadge(p.userId, p.game).orElse(null),
				p.managed ? Boolean.TRUE : null, p.managed && canSeeContact ? p.contact : null);
	}

}
