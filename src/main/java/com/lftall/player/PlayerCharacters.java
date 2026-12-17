package com.lftall.player;

import static com.lftall.common.error.ApiException.invalid;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.lftall.character.CharacterController.GameCharacter;
import com.lftall.character.CharacterRepository;
import com.lftall.common.error.ApiException;
import com.lftall.player.PlayerRepository.PlayerData;

/**
 * 선수 프로필의 주요 요원 · 영웅 · 챔피언 (#163) — characters = 그 게임 목록의 id 최대 3개 (없는 id 400 INVALID_CHARACTER).
 * 관리자가 지운 캐릭터는 프로필에 계속 보이고, 다음에 저장할 때 빠짐. picks 는 예전 표시용 ("키리코 · 아나")
 */
@Component
class PlayerCharacters {

	private static final int MAX_CHARACTERS = 3; // 주요 요원 · 영웅 · 챔피언 (#163)

	private final CharacterRepository characters;

	PlayerCharacters(CharacterRepository characters) {
		this.characters = characters;
	}

	/** PATCH characters: 그 게임 목록의 id 최대 3개 (겹치면 한 번). 없는 id → 400 INVALID_CHARACTER, 지운 캐릭터는 조용히 뺌 */
	List<String> pickCharacters(List<String> list, String game) {
		if (list == null) {
			return new ArrayList<>();
		}
		if (list.contains(null)) {
			throw invalid("characters 는 캐릭터 id 목록입니다");
		}
		LinkedHashSet<String> ids = new LinkedHashSet<>();
		list.forEach(v -> ids.add(v.trim()));
		if (ids.size() > MAX_CHARACTERS) {
			throw invalid("주요 캐릭터는 " + MAX_CHARACTERS + "개까지 고를 수 있습니다");
		}
		if (ids.isEmpty()) {
			return new ArrayList<>();
		}
		if (game == null) {
			throw invalid("게임을 먼저 골라 주세요");
		}
		Map<String, CharacterRepository.Row> rows = characterMap(game, ids);
		List<String> out = new ArrayList<>();
		for (String id : ids) {
			CharacterRepository.Row r = rows.get(id);
			if (r == null) {
				throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CHARACTER", "목록에 없는 캐릭터입니다: " + id);
			}
			if (!r.deleted()) {
				out.add(id);
			}
		}
		return out;
	}

	List<String> activeOnly(String game, List<String> ids) {
		if (game == null) {
			return new ArrayList<>();
		}
		Map<String, CharacterRepository.Row> rows = characterMap(game, ids);
		return new ArrayList<>(ids.stream().filter(id -> rows.containsKey(id) && !rows.get(id).deleted()).toList());
	}

	/** slug → 캐릭터 (지운 것 포함) */
	Map<String, CharacterRepository.Row> characterMap(String game, java.util.Collection<String> ids) {
		Map<String, CharacterRepository.Row> out = new HashMap<>();
		characters.findAll(game, ids).forEach(r -> out.put(r.slug(), r));
		return out;
	}

	/** 그 게임 전체 (선수 찾기 목록용) */
	Map<String, CharacterRepository.Row> characterMap(String game) {
		Map<String, CharacterRepository.Row> out = new HashMap<>();
		if (game != null) {
			characters.all(game).forEach(r -> out.put(r.slug(), r));
		}
		return out;
	}

	/** 고른 순서대로. 지운 캐릭터도 보여 줌 (저장할 때 빠짐), 목록에 아예 없는 id 는 뺌 */
	static List<GameCharacter> resolve(PlayerData p, Map<String, CharacterRepository.Row> rows) {
		if (p.characters == null) {
			return List.of();
		}
		return p.characters.stream().map(rows::get).filter(Objects::nonNull)
				.map(r -> new GameCharacter(r.slug(), r.nameKo(), r.nameEn(), null)).toList();
	}

	/** 예전 표시용 picks: 옮긴 프로필은 "키리코 · 아나", 아직 안 옮긴 건 예전 글 그대로 */
	static String picksText(PlayerData p, List<GameCharacter> chars) {
		if (p.characters == null) {
			return p.picks;
		}
		return chars.isEmpty() ? null : String.join(" · ", chars.stream().map(GameCharacter::name).toList());
	}

}
