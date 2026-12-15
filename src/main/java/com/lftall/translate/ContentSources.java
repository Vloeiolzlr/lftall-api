package com.lftall.translate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.lftall.translate.TranslationRepository.Target;
import com.lftall.translate.TranslationService.Source;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 무엇을 번역하는지 (#199, 2026-12-15 결정). 칸 이름은 응답에 번역을 붙일 때도 같은 이름을 씀.
 * <ul>
 * <li>공고: 글쓴이가 번역을 켰고 공고 · 구단 모두 숨김이 아닐 때. title · employmentDetail ·
 * sections.{i}.heading/body/caption/items.{j}. 목록 카드 설명(description)은 번역된 첫 문단에서 만듦</li>
 * <li>선수 · 스태프 프로필: 자동. 목록에 나오는 프로필(listed, 숨김 아님)의 bio · staffNote ·
 * awards.{i}.event/result · teamHistory.{i}.note (#201, 팀 이름 · 연도 · 기간은 안 보냄)</li>
 * <li>구단: 번역 켠 공고가 하나라도 있고 숨김이 아닐 때. intro · sections.{i}.heading/body/items.{j}</li>
 * </ul>
 * 닉네임 · 팀 이름 · 연락처 · 링크 · 지원 질문은 보내지 않음. 클랜 · 대회 · 공지는 번역 안 함.
 */
public final class ContentSources {

	private ContentSources() {
	}

	/** 빈 칸은 넣지 않음 */
	static void put(Map<String, String> out, String key, String v) {
		if (v != null && !v.isBlank()) {
			out.put(key, v);
		}
	}

	/** jsonb 블록 배열 → sections.{i}.{칸} (이미지 블록은 caption 만) */
	static void sections(Map<String, String> out, JsonMapper json, String sectionsJson, boolean caption) {
		if (sectionsJson == null) {
			return;
		}
		JsonNode arr = json.readTree(sectionsJson);
		for (int i = 0; i < arr.size(); i++) {
			JsonNode s = arr.get(i);
			String pre = "sections." + i + ".";
			put(out, pre + "heading", text(s, "heading"));
			put(out, pre + "body", text(s, "body"));
			if (caption) {
				put(out, pre + "caption", text(s, "caption"));
			}
			JsonNode items = s.get("items");
			if (items != null && items.isArray()) {
				for (int j = 0; j < items.size(); j++) {
					put(out, pre + "items." + j, items.get(j).isString() ? items.get(j).asString() : null);
				}
			}
		}
	}

	private static String text(JsonNode n, String key) {
		JsonNode v = n.get(key);
		return v == null || !v.isString() ? null : v.asString();
	}

	@Component
	static class Postings implements Source {

		private final JdbcTemplate jdbc;
		private final JsonMapper json;

		Postings(JdbcTemplate jdbc, JsonMapper json) {
			this.jdbc = jdbc;
			this.json = json;
		}

		@Override
		public Target target() {
			return Target.POSTING;
		}

		@Override
		public Optional<Map<String, String>> fields(UUID id) {
			List<Map<String, String>> rows = jdbc.query("""
					SELECT p.title, p.employment_detail, p.sections::text FROM postings p JOIN orgs o ON o.id = p.org_id
					 WHERE p.id = ? AND p.translate_en AND p.hidden_at IS NULL AND o.hidden_at IS NULL""",
					(rs, i) -> {
						Map<String, String> out = new LinkedHashMap<>();
						put(out, "title", rs.getString(1));
						put(out, "employmentDetail", rs.getString(2));
						sections(out, json, rs.getString(3), true);
						return out;
					}, id);
			return rows.stream().findFirst();
		}

	}

	@Component
	static class Players implements Source {

		private final JdbcTemplate jdbc;
		private final JsonMapper json;

		Players(JdbcTemplate jdbc, JsonMapper json) {
			this.jdbc = jdbc;
			this.json = json;
		}

		@Override
		public Target target() {
			return Target.PLAYER;
		}

		@Override
		public Optional<Map<String, String>> fields(UUID id) {
			List<Map<String, String>> rows = jdbc.query("""
					SELECT bio, staff_note, awards::text, team_history::text FROM player_profiles
					 WHERE id = ? AND listed AND hidden_at IS NULL""",
					(rs, i) -> {
						Map<String, String> out = new LinkedHashMap<>();
						put(out, "bio", rs.getString(1));
						put(out, "staffNote", rs.getString(2));
						list(out, "awards", rs.getString(3), "event", "result");
						list(out, "teamHistory", rs.getString(4), "note");
						return out;
					}, id);
			return rows.stream().findFirst();
		}

		/** jsonb 배열 → {name}.{i}.{칸} (적힌 칸만) */
		private void list(Map<String, String> out, String name, String arrJson, String... keys) {
			if (arrJson == null) {
				return;
			}
			JsonNode arr = json.readTree(arrJson);
			for (int i = 0; i < arr.size(); i++) {
				for (String k : keys) {
					put(out, name + "." + i + "." + k, text(arr.get(i), k));
				}
			}
		}

	}

	@Component
	static class Orgs implements Source {

		private final JdbcTemplate jdbc;
		private final JsonMapper json;

		Orgs(JdbcTemplate jdbc, JsonMapper json) {
			this.jdbc = jdbc;
			this.json = json;
		}

		@Override
		public Target target() {
			return Target.ORG;
		}

		@Override
		public Optional<Map<String, String>> fields(UUID id) {
			List<Map<String, String>> rows = jdbc.query("""
					SELECT o.intro, o.sections::text FROM orgs o
					 WHERE o.id = ? AND o.hidden_at IS NULL
					   AND exists (SELECT 1 FROM postings p WHERE p.org_id = o.id AND p.translate_en AND p.hidden_at IS NULL)""",
					(rs, i) -> {
						Map<String, String> out = new LinkedHashMap<>();
						put(out, "intro", rs.getString(1));
						sections(out, json, rs.getString(2), false);
						return out;
					}, id);
			return rows.stream().findFirst();
		}

	}

}
