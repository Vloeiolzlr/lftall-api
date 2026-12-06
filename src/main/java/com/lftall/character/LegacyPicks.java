package com.lftall.character;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 예전 자유 입력(picks) → 고른 캐릭터(characters) 로 옮기기 (#163, 2026-12-07 결정: 맞춘 것만 옮기고 나머지는 버림).
 * 자동 갱신이 끝날 때마다 돌고, characters 가 NULL 인 프로필만 → 여러 번 돌아도 안전.
 * 맞추기: 띄어쓰기 · 점 · 쉼표 · 콜론 · 대소문자를 무시하고 한국어 이름 · 영어 이름 · id 와 비교.
 * "요루 피닉스", "제트,클로브.체임버", "Jett Hush Neon", "솔저: 76", "제트팩 캣", "D.Va" 모두 맞춤 (붙은 조각 3개까지 이어 봄)
 */
@Component
public class LegacyPicks {

	private static final int MAX = 3;
	private static final int MAX_JOIN = 3; // 이름 하나가 조각 몇 개로 나뉠 수 있나 ("솔저: 76" → 솔저 + 76)

	private final JdbcTemplate jdbc;
	private final CharacterRepository characters;

	public LegacyPicks(JdbcTemplate jdbc, CharacterRepository characters) {
		this.jdbc = jdbc;
		this.characters = characters;
	}

	/** 옮긴 프로필 수. 그 게임 목록이 아직 비어 있으면 그 게임은 다음에 */
	public int migrate() {
		Map<String, Map<String, String>> keysByGame = new HashMap<>();
		int n = 0;
		for (var row : jdbc.queryForList("""
				SELECT id, game, picks FROM player_profiles
				WHERE characters IS NULL AND game IS NOT NULL""")) {
			String game = (String) row.get("game");
			Map<String, String> keys = keysByGame.computeIfAbsent(game, this::keys);
			if (keys.isEmpty()) {
				continue;
			}
			List<String> picked = match((String) row.get("picks"), keys);
			n += jdbc.update("UPDATE player_profiles SET characters = ?::text[] WHERE id = ? AND characters IS NULL",
					picked.toArray(String[]::new), (UUID) row.get("id"));
		}
		return n;
	}

	/** 비교용 글자 → slug (지운 캐릭터는 빼고) */
	private Map<String, String> keys(String game) {
		Map<String, String> out = new HashMap<>();
		for (CharacterRepository.Row r : characters.active(game)) {
			out.putIfAbsent(norm(r.slug()), r.slug());
			out.putIfAbsent(norm(r.nameEn()), r.slug());
			out.put(norm(r.nameKo()), r.slug());
		}
		out.remove("");
		return out;
	}

	/** 예전 글 → slug 최대 3개 (적힌 순서, 겹치면 한 번) */
	static List<String> match(String text, Map<String, String> keys) {
		List<String> out = new ArrayList<>();
		if (text == null || text.isBlank()) {
			return out;
		}
		String[] parts = text.split("[\\s,.:·/|、;&+()\\[\\]'\"-]+");
		List<String> tokens = new ArrayList<>();
		for (String p : parts) {
			String t = norm(p);
			if (!t.isEmpty()) {
				tokens.add(t);
			}
		}
		int i = 0;
		while (i < tokens.size() && out.size() < MAX) {
			int used = 0;
			for (int len = Math.min(MAX_JOIN, tokens.size() - i); len >= 1; len--) {
				String slug = keys.get(String.join("", tokens.subList(i, i + len)));
				if (slug != null) {
					if (!out.contains(slug)) {
						out.add(slug);
					}
					used = len;
					break;
				}
			}
			i += used == 0 ? 1 : used;
		}
		return out;
	}

	static String norm(String s) {
		return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
	}

}
