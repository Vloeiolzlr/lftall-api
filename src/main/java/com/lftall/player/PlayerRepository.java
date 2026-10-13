package com.lftall.player;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.player.PlayerDtos.Clan;
import com.lftall.player.PlayerDtos.PlayerAward;
import com.lftall.player.PlayerDtos.PlayerLink;
import com.lftall.player.PlayerDtos.SubTier;
import com.lftall.player.PlayerDtos.TeamHistoryEntry;

import tools.jackson.databind.json.JsonMapper;

/**
 * player_profiles 표 읽기 · 쓰기 (SQL 직접). jsonb 컬럼(subTiers · teamHistory · awards · links)은 JSON 문자열로 주고받음.
 * 값은 DB 모양 그대로(게임 OW2 · 지역 KR) — 화면 표시값으로 바꾸는 건 PlayerService.
 */
@Repository
public class PlayerRepository {

	/** 한 줄. PATCH 할 때 바꿔서 update() 로 저장하려고 필드를 열어 둠 */
	static class PlayerData {
		UUID id;
		UUID userId;
		String nickname;
		String realName;
		Integer birthYear;
		String game;
		List<String> roles;
		String position;
		String subPositions;
		String currentTier;
		String tierDivision;
		List<SubTier> subTiers;
		String staffPosition;
		String staffCareer;
		String staffNote;
		String picks;
		String peakTier;
		String level;
		String region;
		String career;
		String bio;
		List<TeamHistoryEntry> teamHistory;
		List<PlayerAward> awards;
		List<PlayerLink> links;
		String avatarUrl;
		String highlightThumbUrl;
		boolean openToOffers;
		boolean listed;
		long views;
		Instant hiddenAt;
		Instant firstSavedAt;
		Instant updatedAt;
	}

	private final JdbcTemplate jdbc;
	private final JsonMapper json;

	public PlayerRepository(JdbcTemplate jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	public Optional<PlayerData> findById(UUID id) {
		return jdbc.query("SELECT * FROM player_profiles WHERE id = ?", this::map, id).stream().findFirst();
	}

	/**
	 * 선수 찾기 목록: 필수 항목을 채웠고(listed) · 신고로 안 숨겨졌고 · 영입 제안 받기가 켜졌고 · 활동 중(ACTIVE)인 회원.
	 * 최근 수정순 최대 limit 명 (필터는 화면에서, 2026-10-13 결정)
	 */
	public List<PlayerData> findListed(int limit) {
		return jdbc.query("""
				SELECT p.* FROM player_profiles p JOIN users u ON u.id = p.user_id
				WHERE p.listed AND p.hidden_at IS NULL AND p.open_to_offers AND u.status = 'ACTIVE'
				ORDER BY p.updated_at DESC, p.id
				LIMIT ?""", this::map, limit);
	}

	public Optional<PlayerData> findByUserId(UUID userId) {
		return jdbc.query("SELECT * FROM player_profiles WHERE user_id = ?", this::map, userId).stream().findFirst();
	}

	/** 가입할 때: 닉네임 · 대표 게임만. 목록엔 아직 안 나옴(listed = false). 헤더 이름도 닉네임으로 맞춤 */
	public UUID insert(UUID userId, String nickname, String game) {
		UUID id = jdbc.queryForObject(
				"INSERT INTO player_profiles (user_id, nickname, game) VALUES (?, ?, ?) RETURNING id",
				UUID.class, userId, nickname, game);
		jdbc.update("UPDATE users SET display_name = ? WHERE id = ? AND display_name <> ?", nickname, userId, nickname);
		return id;
	}

	/** 닉네임은 대소문자 구분 없이 하나 (citext) */
	public boolean nicknameTaken(String nickname, UUID exceptId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM player_profiles WHERE nickname = ? AND id IS DISTINCT FROM ?)",
				Boolean.class, nickname, exceptId));
	}

	/** PATCH 저장. 처음 저장이면 first_saved_at 을 찍고, 헤더 이름(users.display_name)도 닉네임으로 맞춤 */
	public void update(PlayerData p) {
		jdbc.update("""
				UPDATE player_profiles SET
				    nickname = ?, real_name = ?, birth_year = ?, game = ?, roles = string_to_array(?, ','),
				    position = ?, sub_positions = ?, current_tier = ?, tier_division = ?, sub_tiers = ?::jsonb,
				    staff_position = ?, staff_career = ?, staff_note = ?, picks = ?, peak_tier = ?,
				    level = ?, region = ?, career = ?, bio = ?,
				    team_history = ?::jsonb, awards = ?::jsonb, links = ?::jsonb,
				    avatar_url = ?, highlight_thumb_url = ?, open_to_offers = ?, listed = ?,
				    first_saved_at = COALESCE(first_saved_at, now())
				WHERE id = ?""",
				p.nickname, p.realName, p.birthYear, p.game, String.join(",", p.roles),
				p.position, p.subPositions, p.currentTier, p.tierDivision, json.writeValueAsString(p.subTiers),
				p.staffPosition, p.staffCareer, p.staffNote, p.picks, p.peakTier,
				p.level, p.region, p.career, p.bio,
				json.writeValueAsString(p.teamHistory), json.writeValueAsString(p.awards),
				json.writeValueAsString(p.links),
				p.avatarUrl, p.highlightThumbUrl, p.openToOffers, p.listed, p.id);
		jdbc.update("UPDATE users SET display_name = ? WHERE id = ?", p.nickname, p.userId);
	}

	public void setOpenToOffers(UUID id, boolean on) {
		jdbc.update("UPDATE player_profiles SET open_to_offers = ? WHERE id = ?", on, id);
	}

	/** 조회수 +1 (updated_at 은 안 바뀜 — V8 트리거) */
	public void addView(UUID id) {
		jdbc.update("UPDATE player_profiles SET views = views + 1 WHERE id = ?", id);
	}

	/** 연결한 디스코드 아이디 (없으면 빈 값) */
	public Optional<String> discordHandle(UUID userId) {
		return jdbc.queryForList("SELECT handle FROM user_identities WHERE user_id = ? AND provider = 'DISCORD'",
				String.class, userId).stream().findFirst();
	}

	/**
	 * 프로필 소속 배지 { clanId, tag, name, role } — 인증 클랜만. 여러 곳이면 대표 게임 팀이 있는 클랜, 없으면 먼저 들어간 곳
	 */
	public Optional<Clan> clanBadge(UUID userId, String mainGame) {
		return jdbc.query("""
				SELECT c.id::text AS clan_id, c.tag::text AS tag, c.name, m.role
				FROM clan_members m JOIN clans c ON c.id = m.clan_id
				WHERE m.user_id = ? AND c.status = 'APPROVED'
				ORDER BY EXISTS (SELECT 1 FROM clan_team_members tm
				                 WHERE tm.clan_id = m.clan_id AND tm.user_id = m.user_id AND tm.game = ?) DESC,
				         m.joined_at
				LIMIT 1""",
				(rs, i) -> new Clan(rs.getString("clan_id"), rs.getString("tag"), rs.getString("name"),
						rs.getString("role")),
				userId, mainGame).stream().findFirst();
	}

	/** 이 회원이 이 용도로 올린 공개 파일인지 (uploads.storage_key 로) */
	public boolean ownsUpload(UUID userId, String purpose, String storageKey) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM uploads
				               WHERE owner_user_id = ? AND purpose = ? AND storage_key = ? AND NOT is_private)""",
				Boolean.class, userId, purpose, storageKey));
	}

	private PlayerData map(ResultSet rs, int i) throws SQLException {
		PlayerData p = new PlayerData();
		p.id = rs.getObject("id", UUID.class);
		p.userId = rs.getObject("user_id", UUID.class);
		p.nickname = rs.getString("nickname");
		p.realName = rs.getString("real_name");
		p.birthYear = rs.getObject("birth_year") == null ? null : rs.getInt("birth_year");
		p.game = rs.getString("game");
		p.roles = new ArrayList<>(Arrays.asList((String[]) rs.getArray("roles").getArray()));
		p.position = rs.getString("position");
		p.subPositions = rs.getString("sub_positions");
		p.currentTier = rs.getString("current_tier");
		p.tierDivision = rs.getString("tier_division");
		p.subTiers = list(rs.getString("sub_tiers"), SubTier[].class);
		p.staffPosition = rs.getString("staff_position");
		p.staffCareer = rs.getString("staff_career");
		p.staffNote = rs.getString("staff_note");
		p.picks = rs.getString("picks");
		p.peakTier = rs.getString("peak_tier");
		p.level = rs.getString("level");
		p.region = rs.getString("region");
		p.career = rs.getString("career");
		p.bio = rs.getString("bio");
		p.teamHistory = list(rs.getString("team_history"), TeamHistoryEntry[].class);
		p.awards = list(rs.getString("awards"), PlayerAward[].class);
		p.links = list(rs.getString("links"), PlayerLink[].class);
		p.avatarUrl = rs.getString("avatar_url");
		p.highlightThumbUrl = rs.getString("highlight_thumb_url");
		p.openToOffers = rs.getBoolean("open_to_offers");
		p.listed = rs.getBoolean("listed");
		p.views = rs.getLong("views");
		p.hiddenAt = instant(rs, "hidden_at");
		p.firstSavedAt = instant(rs, "first_saved_at");
		p.updatedAt = instant(rs, "updated_at");
		return p;
	}

	private <T> List<T> list(String jsonText, Class<T[]> type) {
		return new ArrayList<>(Arrays.asList(json.readValue(jsonText, type)));
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		var t = rs.getObject(column, java.time.OffsetDateTime.class);
		return t == null ? null : t.toInstant();
	}

}
