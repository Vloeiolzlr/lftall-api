package com.lftall.player;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Region;
import com.lftall.common.error.ApiException;
import com.lftall.player.PlayerDtos.PlayerAward;
import com.lftall.player.PlayerDtos.PlayerLink;
import com.lftall.player.PlayerDtos.PlayerProfile;
import com.lftall.player.PlayerDtos.PlayerSummary;
import com.lftall.player.PlayerDtos.SubTier;
import com.lftall.player.PlayerDtos.TeamHistoryEntry;
import com.lftall.player.PlayerRepository.PlayerData;
import com.lftall.upload.FileStorage;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 선수 프로필 (2026-10-11 결정, #9)
 * - 프로필 줄은 가입할 때 만들어짐 · "me" = 내 프로필
 * - 신고로 숨긴 프로필은 본인 말고는 404 · 본인 아닌 사람이 열면 조회수 +1
 * - discord(연결한 디스코드 아이디): 비로그인 → 뺌 · 로그인 → 영입 제안 받기가 켜졌을 때만 · 본인 → 항상
 * - 수정은 본인(PLAYER)만, 보낸 필드만 바꿈. 사진 url 은 내가 그 용도로 올린 파일이어야 함
 * - 관리자 수정 (#100): 회원 관리에서 같은 칸 전부. 사진 · 하이라이트 썸네일은 지우기만 (새 파일로 바꾸면 400)
 */
@Service
public class PlayerService {

	private static final int MAX_ITEMS = 30; // 팀 이력 · 성적 · 링크 · 다른 포지션 티어 각각
	private static final int LIST_LIMIT = 500; // 선수 찾기 목록 최대 인원 (화면에서 거름)

	private final PlayerRepository players;
	private final FileStorage storage;
	private final JsonMapper json;

	public PlayerService(PlayerRepository players, FileStorage storage, JsonMapper json) {
		this.players = players;
		this.storage = storage;
		this.json = json;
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
			throw nicknameTaken();
		}
		try {
			return players.insert(userId, nick, game);
		}
		catch (DuplicateKeyException e) { // 동시에 같은 닉네임
			throw nicknameTaken();
		}
	}

	/** GET /api/players — 선수 찾기 목록. 선수 · 스태프 둘 다면 두 줄 (선수 탭 · 스태프 탭에 각각) */
	@Transactional(readOnly = true)
	public List<PlayerSummary> list() {
		List<PlayerSummary> out = new ArrayList<>();
		for (PlayerData p : players.findListed(LIST_LIMIT)) {
			String game = Game.valueOf(p.game).label();
			String region = Region.valueOf(p.region).label();
			if (p.roles.contains("PLAYER")) {
				out.add(new PlayerSummary(p.id.toString(), p.nickname, "PLAYER", p.level, game, p.position,
						p.currentTier, region, p.career == null ? "" : p.career, p.picks, p.openToOffers, p.avatarUrl));
			}
			if (p.roles.contains("STAFF")) {
				String career = p.staffCareer == null ? "" : p.staffCareer;
				out.add(new PlayerSummary(p.id.toString(), p.nickname, "STAFF", p.level, game, p.staffPosition,
						career, region, career, p.staffNote, p.openToOffers, p.avatarUrl));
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
		if (!owner) {
			players.addView(p.id);
			p.views++;
		}
		return toProfile(p, viewer, owner);
	}

	/** PATCH /api/players/{id} — PlayerProfile 일부. 보낸 키만 바꾸고, null · 빈 문자열은 지움 */
	@Transactional
	public PlayerProfile update(String id, AuthSession viewer, Map<String, Object> body) {
		PlayerData p = findOwned(id, viewer);
		save(p, body, false);
		return toProfile(players.findById(p.id).orElseThrow(), viewer, true);
	}

	/** 관리자 회원 관리 — 그 회원의 프로필 (본인이 보는 모양, 조회수 안 올림). 선수가 아니면 빈 값 (#100) */
	@Transactional(readOnly = true)
	public Optional<PlayerProfile> adminGet(UUID userId) {
		return players.findByUserId(userId).map(p -> toProfile(p, null, true));
	}

	/** 관리자 회원 관리 — 회원 PATCH 와 같은 칸 · 같은 검사, 사진은 지우기만 (#100) */
	@Transactional
	public PlayerProfile adminUpdate(UUID userId, Map<String, Object> body) {
		PlayerData p = players.findByUserId(userId).orElseThrow(ApiException::notFound);
		save(p, body, true);
		return toProfile(players.findById(p.id).orElseThrow(), null, true);
	}

	/** 보낸 키만 바꾸고 저장. byAdmin = 관리자 수정 (사진은 지우기만) */
	private void save(PlayerData p, Map<String, Object> body, boolean byAdmin) {
		if (body.containsKey("nickname")) {
			String nick = text(body, "nickname", 30);
			if (nick == null) {
				throw invalid("닉네임을 입력해 주세요");
			}
			if (players.nicknameTaken(nick, p.id)) {
				throw nicknameTaken();
			}
			p.nickname = nick;
		}
		if (body.containsKey("realName")) p.realName = text(body, "realName", 30);
		if (body.containsKey("birthYear")) p.birthYear = birthYear(body.get("birthYear"));
		if (body.containsKey("gameTitle")) {
			String v = text(body, "gameTitle", 30);
			p.game = v == null ? null : Game.parse(v).orElseThrow(() -> invalid("게임(gameTitle)을 확인해 주세요")).name();
		}
		if (body.containsKey("roles")) p.roles = roles(body.get("roles"));
		if (body.containsKey("position")) p.position = text(body, "position", 30);
		if (body.containsKey("subPositions")) p.subPositions = text(body, "subPositions", 100);
		if (body.containsKey("currentTier")) p.currentTier = text(body, "currentTier", 30);
		if (body.containsKey("tierDivision")) p.tierDivision = text(body, "tierDivision", 10);
		if (body.containsKey("subTiers")) p.subTiers = items(body, "subTiers", SubTier[].class);
		if (body.containsKey("staffPosition")) p.staffPosition = text(body, "staffPosition", 30);
		if (body.containsKey("staffCareer")) p.staffCareer = text(body, "staffCareer", 100);
		if (body.containsKey("staffNote")) p.staffNote = text(body, "staffNote", 300);
		if (body.containsKey("picks")) p.picks = text(body, "picks", 100);
		if (body.containsKey("peakTier")) p.peakTier = text(body, "peakTier", 100);
		if (body.containsKey("level")) {
			String v = text(body, "level", 10);
			if (v != null && !v.equals("PRO") && !v.equals("AMATEUR")) {
				throw invalid("레벨(level)은 PRO · AMATEUR 중 하나입니다");
			}
			p.level = v;
		}
		if (body.containsKey("region")) {
			String v = text(body, "region", 10);
			p.region = v == null ? null : Region.parse(v).orElseThrow(() -> invalid("지역(region)을 확인해 주세요")).name();
		}
		if (body.containsKey("career")) p.career = text(body, "career", 100);
		if (body.containsKey("bio")) p.bio = text(body, "bio", 2000);
		if (body.containsKey("teamHistory")) p.teamHistory = items(body, "teamHistory", TeamHistoryEntry[].class);
		if (body.containsKey("awards")) p.awards = items(body, "awards", PlayerAward[].class);
		if (body.containsKey("links")) p.links = items(body, "links", PlayerLink[].class);
		if (body.containsKey("avatarUrl")) {
			p.avatarUrl = uploadUrl(body, "avatarUrl", "AVATAR", p.avatarUrl, p.userId, byAdmin);
		}
		if (body.containsKey("highlightThumbUrl")) {
			p.highlightThumbUrl = uploadUrl(body, "highlightThumbUrl", "HIGHLIGHT", p.highlightThumbUrl, p.userId,
					byAdmin);
		}
		if (body.containsKey("openToOffers")) {
			if (!(body.get("openToOffers") instanceof Boolean on)) {
				throw invalid("openToOffers 는 true · false 입니다");
			}
			p.openToOffers = on;
		}
		// playerId · views · updatedAt · isNew · clan · discord 는 보내도 무시

		check(p);
		p.listed = isComplete(p);
		try {
			players.update(p);
		}
		catch (DuplicateKeyException e) {
			throw nicknameTaken();
		}
	}

	/** PATCH /api/players/{id}/offers */
	@Transactional
	public void setOpenToOffers(String id, AuthSession viewer, Boolean on) {
		if (on == null) {
			throw invalid("openToOffers 는 true · false 입니다");
		}
		players.setOpenToOffers(findOwned(id, viewer).id, on);
	}

	// ─────────── 안쪽 ───────────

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

	private PlayerProfile toProfile(PlayerData p, AuthSession viewer, boolean owner) {
		String discord = null;
		if (owner || (viewer != null && p.openToOffers)) {
			discord = players.discordHandle(p.userId).orElse(null);
		}
		return new PlayerProfile(p.id.toString(), p.nickname, p.realName, p.birthYear,
				p.game == null ? null : Game.valueOf(p.game).label(), p.roles,
				p.position, p.subPositions, p.currentTier, p.tierDivision, p.subTiers,
				p.staffPosition, p.staffCareer, p.staffNote, p.picks, p.peakTier,
				p.level, p.region == null ? null : Region.valueOf(p.region).label(), p.career, p.bio,
				p.teamHistory, p.awards, p.links, p.avatarUrl, p.highlightThumbUrl,
				p.openToOffers, discord, p.views, p.updatedAt,
				p.firstSavedAt == null ? Boolean.TRUE : null, players.clanBadge(p.userId, p.game).orElse(null));
	}

	/** 선수 찾기에 나오는 조건: 게임 · 지역 · 레벨 + 선수면 포지션 · 티어, 스태프면 직무 */
	private static boolean isComplete(PlayerData p) {
		return p.game != null && p.region != null && p.level != null
				&& (!p.roles.contains("PLAYER") || (p.position != null && p.currentTier != null))
				&& (!p.roles.contains("STAFF") || p.staffPosition != null);
	}

	/** 목록 항목 안의 필수 값 · 길이 */
	private static void check(PlayerData p) {
		for (SubTier t : p.subTiers) {
			need(t.position(), 30, "subTiers.position");
			need(t.tier(), 30, "subTiers.tier");
			max(t.division(), 10, "subTiers.division");
		}
		for (TeamHistoryEntry t : p.teamHistory) {
			need(t.teamName(), 50, "teamHistory.teamName");
			need(t.period(), 50, "teamHistory.period");
			max(t.role(), 30, "teamHistory.role");
			max(t.note(), 200, "teamHistory.note");
		}
		for (PlayerAward a : p.awards) {
			need(a.year(), 10, "awards.year");
			need(a.event(), 100, "awards.event");
			need(a.team(), 50, "awards.team");
			need(a.result(), 50, "awards.result");
		}
		for (PlayerLink l : p.links) {
			need(l.kind(), 30, "links.kind");
			need(l.label(), 100, "links.label");
			max(l.url(), 500, "links.url");
			if (l.url() != null && !l.url().isBlank() && !l.url().matches("(?i)^https?://\\S+$")) {
				throw invalid("links.url 은 http(s) 주소여야 합니다");
			}
		}
	}

	/** 사진 url: 그대로면 통과, 바뀌었으면 내가 이 용도로 올린 공개 파일인지 확인. 관리자는 지우기만 */
	private String uploadUrl(Map<String, Object> body, String key, String purpose, String current, UUID userId,
			boolean byAdmin) {
		String url = text(body, key, 500);
		if (url == null || url.equals(current)) {
			return url;
		}
		if (byAdmin) {
			throw adminImageDeleteOnly();
		}
		String prefix = storage.publicUrl("");
		boolean ok = url.startsWith(prefix) && players.ownsUpload(userId, purpose, url.substring(prefix.length()));
		if (!ok) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD", "직접 올린 사진만 쓸 수 있습니다");
		}
		return url;
	}

	private static String text(Map<String, Object> body, String key, int maxLength) {
		Object v = body.get(key);
		if (v == null) {
			return null;
		}
		if (!(v instanceof String s)) {
			throw invalid(key + " 값을 확인해 주세요");
		}
		String t = s.strip();
		if (t.length() > maxLength) {
			throw invalid(key + " 는 " + maxLength + "자까지입니다");
		}
		return t.isEmpty() ? null : t;
	}

	private static Integer birthYear(Object v) {
		if (v == null) {
			return null;
		}
		if (!(v instanceof Number n) || n.doubleValue() != n.intValue() || n.intValue() < 1900 || n.intValue() > 2100) {
			throw invalid("birthYear 값을 확인해 주세요");
		}
		return n.intValue();
	}

	private static List<String> roles(Object v) {
		if (!(v instanceof List<?> list) || list.isEmpty()) {
			throw invalid("roles 는 PLAYER · STAFF 중 하나 이상입니다");
		}
		var set = new LinkedHashSet<String>();
		for (Object r : list) {
			if (!"PLAYER".equals(r) && !"STAFF".equals(r)) {
				throw invalid("roles 는 PLAYER · STAFF 중 하나 이상입니다");
			}
			set.add((String) r);
		}
		return new ArrayList<>(set);
	}

	/** JSON 배열 → 목록 (null 이면 빈 목록) */
	private <T> List<T> items(Map<String, Object> body, String key, Class<T[]> type) {
		Object v = body.get(key);
		if (v == null) {
			return new ArrayList<>();
		}
		if (!(v instanceof List<?> list) || list.size() > MAX_ITEMS) {
			throw invalid(key + " 는 " + MAX_ITEMS + "개까지의 목록입니다");
		}
		try {
			return new ArrayList<>(List.of(json.convertValue(v, type)));
		}
		catch (JacksonException | IllegalArgumentException | NullPointerException e) {
			throw invalid(key + " 값을 확인해 주세요");
		}
	}

	private static void need(String v, int maxLength, String name) {
		if (v == null || v.isBlank()) {
			throw invalid(name + " 을 입력해 주세요");
		}
		max(v, maxLength, name);
	}

	private static void max(String v, int maxLength, String name) {
		if (v != null && v.length() > maxLength) {
			throw invalid(name + " 는 " + maxLength + "자까지입니다");
		}
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

	static ApiException adminImageDeleteOnly() {
		return new ApiException(HttpStatus.BAD_REQUEST, "ADMIN_IMAGE_DELETE_ONLY", "관리자는 사진을 지우기만 할 수 있습니다");
	}

	private static ApiException nicknameTaken() {
		return new ApiException(HttpStatus.CONFLICT, "NICKNAME_TAKEN", "이미 쓰고 있는 닉네임입니다");
	}

}
