package com.lftall.character;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 게임별 캐릭터 목록 (V41 game_characters, #163). game = 코드(OW2 · VAL · LOL), slug = 응답의 id.
 * 지운 것(deleted_at)은 목록 · 선택에서 빠지지만 행은 남김 → 자동 갱신이 되살리지 않음
 */
@Repository
public class CharacterRepository {

	public record Row(String game, String slug, String nameKo, String nameEn, String source, boolean deleted) {
	}

	private static final String COLUMNS = "game, slug, name_ko, name_en, source, deleted_at IS NOT NULL AS deleted";

	/** 한국어 이름 순 (영문 · 숫자로 시작하는 이름이 먼저, 그다음 가나다) */
	private static final String ORDER = " ORDER BY name_ko COLLATE \"C\", slug";

	private final JdbcTemplate jdbc;

	public CharacterRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 고를 수 있는 것 (지운 것 빼고) */
	public List<Row> active(String game) {
		return jdbc.query("SELECT " + COLUMNS + " FROM game_characters WHERE game = ? AND deleted_at IS NULL" + ORDER,
				CharacterRepository::row, game);
	}

	/** 지운 것까지 전부 (관리자 화면 · 자동 갱신) */
	public List<Row> all(String game) {
		return jdbc.query("SELECT " + COLUMNS + " FROM game_characters WHERE game = ?" + ORDER,
				CharacterRepository::row, game);
	}

	public Optional<Row> find(String game, String slug) {
		return jdbc.query("SELECT " + COLUMNS + " FROM game_characters WHERE game = ? AND slug = ?",
				CharacterRepository::row, game, slug).stream().findFirst();
	}

	/** slug 들 중 있는 것 (지운 것 포함 — 프로필에 이미 고른 건 지워도 보여 줌) */
	public List<Row> findAll(String game, Collection<String> slugs) {
		if (slugs.isEmpty()) {
			return List.of();
		}
		return jdbc.query("SELECT " + COLUMNS + " FROM game_characters WHERE game = ? AND slug = ANY (?::text[])",
				CharacterRepository::row, game, slugs.toArray(String[]::new));
	}

	public long countActive(String game) {
		Long n = jdbc.queryForObject("SELECT count(*) FROM game_characters WHERE game = ? AND deleted_at IS NULL",
				Long.class, game);
		return n == null ? 0 : n;
	}

	/**
	 * 자동 갱신: 처음 보는 캐릭터면 추가 (true). 이미 있으면 살아 있는 AUTO 행만 이름을 맞춤, 지운 건 그대로 둠.
	 * 같은 한국어 이름이 이미 살아 있으면 (관리자가 먼저 넣음) 건너뜀
	 */
	public boolean upsertAuto(String game, String slug, String nameKo, String nameEn) {
		int added = jdbc.update("""
				INSERT INTO game_characters (game, slug, name_ko, name_en, source)
				SELECT ?, ?, ?, ?, 'AUTO'
				WHERE NOT EXISTS (SELECT 1 FROM game_characters
				                  WHERE game = ? AND (slug = ? OR (deleted_at IS NULL AND lower(name_ko) = lower(?))))""",
				game, slug, nameKo, nameEn, game, slug, nameKo);
		if (added > 0) {
			return true;
		}
		jdbc.update("""
				UPDATE game_characters SET name_ko = ?, name_en = ?
				WHERE game = ? AND slug = ? AND source = 'AUTO' AND deleted_at IS NULL
				  AND (name_ko <> ? OR name_en <> ?)
				  AND NOT EXISTS (SELECT 1 FROM game_characters o WHERE o.game = ? AND o.slug <> ?
				                  AND o.deleted_at IS NULL AND lower(o.name_ko) = lower(?))""",
				nameKo, nameEn, game, slug, nameKo, nameEn, game, slug, nameKo);
		return false;
	}

	/** 관리자 추가 (새로 넣거나, 지운 걸 되살리며 이름을 바꿈) */
	public void upsertAdmin(String game, String slug, String nameKo, String nameEn) {
		jdbc.update("""
				INSERT INTO game_characters (game, slug, name_ko, name_en, source) VALUES (?, ?, ?, ?, 'ADMIN')
				ON CONFLICT (game, slug) DO UPDATE
				SET name_ko = EXCLUDED.name_ko, name_en = EXCLUDED.name_en, deleted_at = NULL""",
				game, slug, nameKo, nameEn);
	}

	/** 관리자 삭제 → 목록에서 빠짐 (행은 남김) */
	public boolean softDelete(String game, String slug) {
		return jdbc.update("UPDATE game_characters SET deleted_at = now() WHERE game = ? AND slug = ? AND deleted_at IS NULL",
				game, slug) > 0;
	}

	private static Row row(ResultSet rs, int n) throws SQLException {
		return new Row(rs.getString("game"), rs.getString("slug"), rs.getString("name_ko"), rs.getString("name_en"),
				rs.getString("source"), rs.getBoolean("deleted"));
	}

	// ─────────── 예전 글 → 캐릭터 옮기기 (LegacyPicks, #217) ───────────

	/** 아직 캐릭터를 안 고른 프로필의 예전 글 */
	record LegacyRow(UUID profileId, String game, String picks) {
	}

	public List<LegacyRow> legacyPicks() {
		return jdbc.query("""
				SELECT id, game, picks FROM player_profiles
				WHERE characters IS NULL AND game IS NOT NULL""",
				(rs, i) -> new LegacyRow(rs.getObject("id", UUID.class), rs.getString("game"), rs.getString("picks")));
	}

	/** 아직 비어 있을 때만 채움 → 바꾼 줄 수 */
	public int setCharactersIfEmpty(UUID profileId, List<String> slugs) {
		return jdbc.update("UPDATE player_profiles SET characters = ?::text[] WHERE id = ? AND characters IS NULL",
				slugs.toArray(String[]::new), profileId);
	}

}
