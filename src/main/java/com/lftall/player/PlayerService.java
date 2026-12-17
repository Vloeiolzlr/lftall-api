package com.lftall.player;

import static com.lftall.common.error.ApiException.invalid;

import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.character.CharacterController.GameCharacter;
import com.lftall.character.CharacterRepository;
import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Region;
import com.lftall.common.ListSort;
import com.lftall.common.error.ApiException;
import com.lftall.player.PlayerDtos.PlayerPatch;
import com.lftall.player.PlayerDtos.PlayerProfile;
import com.lftall.player.PlayerDtos.PlayerSummary;
import com.lftall.player.PlayerRepository.PlayerData;
import com.lftall.site.ViewCounter;

/**
 * 선수 프로필 (2026-10-11 결정, #9)
 * - 프로필 줄은 가입할 때 만들어짐 · "me" = 내 프로필
 * - 신고로 숨긴 프로필은 본인 말고는 404 · 본인 아닌 사람이 열면 조회수 +1
 * - 수정은 본인(PLAYER)만 — 저장 규칙은 PlayerWriter, 화면 모양은 PlayerProfileMapper, 캐릭터는 PlayerCharacters
 * - 관리자 회원 수정 · 대신 등록은 ManagedPlayerService
 */
@Service
public class PlayerService {

	private static final int LIST_LIMIT = 500; // 선수 찾기 목록 최대 인원 (화면에서 거름)

	private final PlayerRepository players;
	private final ViewCounter viewCounter;
	private final PlayerCharacters chars;
	private final PlayerWriter writer;
	private final PlayerProfileMapper mapper;

	public PlayerService(PlayerRepository players, ViewCounter viewCounter, PlayerCharacters chars, PlayerWriter writer,
			PlayerProfileMapper mapper) {
		this.players = players;
		this.viewCounter = viewCounter;
		this.chars = chars;
		this.writer = writer;
		this.mapper = mapper;
	}

	/**
	 * 가입할 때 프로필 줄 만들기. mainGameTitle 은 "오버워치 2" · "OW2" 둘 다 받음 (없으면 비움).
	 * autoSuffix: 구글 · 디스코드 첫 로그인처럼 닉네임을 사람이 고르지 않았으면, 겹칠 때 뒤에 숫자 4자리를 붙임.
	 */
	@Transactional
	public UUID createForSignup(UUID userId, String nickname, String mainGameTitle, boolean autoSuffix) {
		String game = null;
		if (mainGameTitle != null && !mainGameTitle.isBlank()) {
			game = Game.parse(mainGameTitle).orElseThrow(() -> invalid("대표 게임(mainGameTitle)을 확인해 주세요")).name();
		}
		String nick = nickname.strip();
		if (autoSuffix) {
			String base = nick.length() > 25 ? nick.substring(0, 25) : nick;
			for (int i = 0; players.nicknameTaken(nick, null) && i < 20; i++) {
				nick = base + ThreadLocalRandom.current().nextInt(1000, 10000);
			}
		}
		if (players.nicknameTaken(nick, null)) {
			throw PlayerWriter.nicknameTaken();
		}
		try {
			return players.insert(userId, nick, game);
		}
		catch (DuplicateKeyException e) { // 동시에 같은 닉네임
			throw PlayerWriter.nicknameTaken();
		}
	}

	/** GET /api/players — 선수 찾기 목록. 선수 · 스태프 둘 다면 두 줄 (선수 탭 · 스태프 탭에 각각) */
	@Transactional(readOnly = true)
	public List<PlayerSummary> list(ListSort sort) {
		List<PlayerSummary> out = new ArrayList<>();
		Map<String, Map<String, CharacterRepository.Row>> byGame = new HashMap<>(); // 게임별 캐릭터 목록 (한 번씩만 읽음)
		for (PlayerData p : players.findListed(sort, LIST_LIMIT)) {
			String game = Game.valueOf(p.game).label();
			String region = Region.valueOf(p.region).label();
			Boolean managed = p.managed ? Boolean.TRUE : null;
			if (p.roles.contains("PLAYER")) {
				List<GameCharacter> picked = PlayerCharacters.resolve(p, byGame.computeIfAbsent(p.game, chars::characterMap));
				out.add(new PlayerSummary(p.id.toString(), p.nickname, "PLAYER", p.level, game, p.position,
						p.subPositions, p.currentTier, p.rankPoints, p.rankServer, region, p.career == null ? "" : p.career, PlayerCharacters.picksText(p, picked), picked,
						p.openToOffers, p.avatarUrl, managed));
			}
			if (p.roles.contains("STAFF")) {
				String career = p.staffCareer == null ? "" : p.staffCareer;
				out.add(new PlayerSummary(p.id.toString(), p.nickname, "STAFF", p.level, game, p.staffPosition,
						null, career, null, null, region, career, p.staffNote, null, p.openToOffers, p.avatarUrl, managed));
			}
		}
		return out;
	}

	/** GET /api/players/{id} · /api/players/me */
	@Transactional
	public PlayerProfile get(String id, AuthSession viewer) {
		PlayerData p = find(id, viewer);
		boolean owner = viewer != null && viewer.userId().equals(p.userId);
		if (p.hiddenAt != null && !owner) {
			throw ApiException.notFound();
		}
		if (viewCounter.count(viewer, owner, () -> players.addView(p.id))) {
			p.views++;
		}
		return mapper.toProfile(p, viewer, owner);
	}

	/** PATCH /api/players/{id} — PlayerProfile 일부. 보낸 키만 바꾸고, null · 빈 문자열은 지움 */
	@Transactional
	public PlayerProfile update(String id, AuthSession viewer, PlayerPatch body) {
		PlayerData p = findOwned(id, viewer);
		writer.save(p, body, p.userId);
		return mapper.toProfile(players.findById(p.id).orElseThrow(), viewer, true);
	}

	/** PATCH /api/players/{id}/offers */
	@Transactional
	public void setOpenToOffers(String id, AuthSession viewer, Boolean on) {
		if (on == null) {
			throw invalid("openToOffers 는 true · false 입니다");
		}
		players.setOpenToOffers(findOwned(id, viewer).id, on);
	}

	private PlayerData find(String id, AuthSession viewer) {
		if ("me".equals(id)) {
			if (viewer == null) {
				throw ApiException.unauthorized();
			}
			return players.findByUserId(viewer.userId()).orElseThrow(ApiException::notFound);
		}
		UUID uuid;
		try {
			uuid = UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
		return players.findById(uuid).orElseThrow(ApiException::notFound);
	}

	/** 본인(PLAYER) 프로필만. 남의 것이면 403 NOT_PROFILE_OWNER */
	private PlayerData findOwned(String id, AuthSession viewer) {
		PlayerData p = find(id, viewer);
		if (viewer.role() != User.Role.PLAYER || !viewer.userId().equals(p.userId)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_PROFILE_OWNER", "내 프로필만 수정할 수 있습니다");
		}
		return p;
	}

}
