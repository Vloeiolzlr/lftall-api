package com.lftall.player;

import java.time.Year;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
import com.lftall.common.text.RichText;
import com.lftall.player.PlayerDtos.ManagedPlayer;
import com.lftall.player.PlayerDtos.PlayerAward;
import com.lftall.player.PlayerDtos.PlayerLink;
import com.lftall.player.PlayerDtos.PlayerProfile;
import com.lftall.player.PlayerDtos.PlayerSummary;
import com.lftall.player.PlayerDtos.SubTier;
import com.lftall.player.PlayerDtos.TeamHistoryEntry;
import com.lftall.player.PlayerRepository.PlayerData;
import com.lftall.upload.FileStorage;
import com.lftall.site.AdminIps;
import com.lftall.translate.TranslationRepository.Target;
import com.lftall.translate.TranslationService;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 선수 프로필 (2026-10-11 결정, #9)
 * - 프로필 줄은 가입할 때 만들어짐 · "me" = 내 프로필
 * - 신고로 숨긴 프로필은 본인 말고는 404 · 본인 아닌 사람이 열면 조회수 +1
 * - discord(연결한 디스코드 아이디): 비로그인 → 뺌 · 로그인 → 영입 제안 받기가 켜졌을 때만 · 본인 → 항상
 * - 수정은 본인(PLAYER)만, 보낸 필드만 바꿈. 사진 url 은 내가 그 용도로 올린 파일이어야 함
 * - 관리자 수정 (#100): 회원 관리에서 같은 칸 전부. 사진 · 하이라이트 썸네일은 지우기만 (새 파일로 바꾸면 400)
 * - 대신 등록 (#126, 2026-10-29 결정 — /player-proxy 1~10 모두 A): 운영자가 본인 허락을 받고 회원 없이 만든 프로필 (managed).
 *   같은 칸 + 연락처(contact, 로그인한 사람에게만 — discord 와 같은 규칙) + 허락 메모(필수, 관리자만).
 *   만 14세 이상 확인 필수, 태어난 해로 14세 미만이 분명하면 400 UNDER_14. 사진은 그 관리자가 올린 파일.
 *   닉네임 중복 검사에서 빠짐 (본인이 같은 닉네임으로 가입 가능). 넘겨주기 = 가입 때 생긴 빈 프로필 대신 이 프로필을 그 회원에게 붙임
 * - 주요 요원 · 영웅 · 챔피언 (#163): characters = 그 게임 목록의 id 최대 3개 (없는 id 400 INVALID_CHARACTER).
 *   게임을 바꾸면 비움. 관리자가 지운 캐릭터는 프로필에 계속 보이고, 다음에 저장할 때 빠짐.
 *   picks 는 예전 표시용 ("키리코 · 아나"), 아직 안 옮긴 프로필(characters null)은 예전 글 그대로
 */
@Service
public class PlayerService {

	private static final int MAX_ITEMS = 30; // 팀 이력 · 성적 · 링크 · 다른 포지션 티어 각각
	private static final int LIST_LIMIT = 500; // 선수 찾기 목록 최대 인원 (화면에서 거름)
	private static final int MAX_CHARACTERS = 3; // 주요 요원 · 영웅 · 챔피언 (#163)
	private static final int MIN_AGE = 14; // 대신 등록할 수 있는 나이 (14세 미만은 법정대리인 동의 필요)

	private final PlayerRepository players;
	private final AdminIps adminIps;
	private final CharacterRepository characters;
	private final FileStorage storage;
	private final JsonMapper json;
	private final TranslationService translations;

	public PlayerService(PlayerRepository players, CharacterRepository characters, FileStorage storage,
			JsonMapper json, AdminIps adminIps, TranslationService translations) {
		this.adminIps = adminIps;
		this.translations = translations;
		this.players = players;
		this.characters = characters;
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
	public List<PlayerSummary> list(ListSort sort) {
		List<PlayerSummary> out = new ArrayList<>();
		Map<String, Map<String, CharacterRepository.Row>> byGame = new HashMap<>(); // 게임별 캐릭터 목록 (한 번씩만 읽음)
		for (PlayerData p : players.findListed(sort, LIST_LIMIT)) {
			String game = Game.valueOf(p.game).label();
			String region = Region.valueOf(p.region).label();
			Boolean managed = p.managed ? Boolean.TRUE : null;
			if (p.roles.contains("PLAYER")) {
				List<GameCharacter> chars = resolve(p, byGame.computeIfAbsent(p.game, this::characterMap));
				out.add(new PlayerSummary(p.id.toString(), p.nickname, "PLAYER", p.level, game, p.position,
						p.subPositions, p.currentTier, p.rankPoints, p.rankServer, region, p.career == null ? "" : p.career, picksText(p, chars), chars,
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
		if (!owner && !adminIps.skip(viewer)) { // 관리자 계정 · IP 는 안 셈 (#195)
			players.addView(p.id);
			p.views++;
		}
		return toProfile(p, viewer, owner);
	}

	/** PATCH /api/players/{id} — PlayerProfile 일부. 보낸 키만 바꾸고, null · 빈 문자열은 지움 */
	@Transactional
	public PlayerProfile update(String id, AuthSession viewer, Map<String, Object> body) {
		PlayerData p = findOwned(id, viewer);
		save(p, body, p.userId);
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
		save(p, body, null);
		return toProfile(players.findById(p.id).orElseThrow(), null, true);
	}

	// ─────────── 대신 등록 (#126) ───────────

	/** 관리자 목록 — 대신 등록한 프로필 전부 (최근 만든 순) */
	@Transactional(readOnly = true)
	public List<ManagedPlayer> managedList() {
		return players.findManaged().stream().map(this::managed).toList();
	}

	@Transactional(readOnly = true)
	public ManagedPlayer managedGet(UUID id) {
		return players.findById(id).filter(p -> p.managed).map(this::managed).orElseThrow(ApiException::notFound);
	}

	/** 만들기. body = PlayerProfile 과 같은 키 + contact · permissionNote · ageConfirmed. adminUserId = 사진 올린 사람 */
	@Transactional
	public ManagedPlayer managedCreate(Map<String, Object> body, UUID adminUserId) {
		if (!Boolean.TRUE.equals(body.get("ageConfirmed"))) {
			throw invalid("만 14세 이상인지 확인해 주세요 (ageConfirmed)");
		}
		String nick = text(body, "nickname", 30);
		if (nick == null) {
			throw invalid("닉네임을 입력해 주세요");
		}
		String note = permissionNote(body);
		String contact = text(body, "contact", 200);
		PlayerData p = players.findById(players.insertManaged(nick, note)).orElseThrow();
		save(p, body, adminUserId);
		players.setManagedExtra(p.id, contact, note);
		return managedGet(p.id);
	}

	/** 고치기. 보낸 키만 바꿈 (contact · permissionNote 도). 허락 메모는 비울 수 없음 */
	@Transactional
	public ManagedPlayer managedUpdate(UUID id, Map<String, Object> body, UUID adminUserId) {
		PlayerData p = players.lockManaged(id).orElseThrow(ApiException::notFound);
		String note = body.containsKey("permissionNote") ? permissionNote(body) : p.permissionNote;
		String contact = body.containsKey("contact") ? text(body, "contact", 200) : p.contact;
		save(p, body, adminUserId);
		players.setManagedExtra(p.id, contact, note);
		return managedGet(p.id);
	}

	/** 완전 삭제 (본인 요청). 올린 사진은 미사용 파일 정리가 지움 → 지운 닉네임 */
	@Transactional
	public String managedDelete(UUID id) {
		PlayerData p = players.lockManaged(id).orElseThrow(ApiException::notFound);
		players.deleteManaged(p.id);
		translations.remove(Target.PLAYER, p.id);
		return p.nickname;
	}

	/** 넘겨주기 결과 — overwritten = 그 회원이 저장했던 프로필을 지우고 덮어썼는지 */
	public record Handed(String nickname, boolean overwritten) {
	}

	/**
	 * 넘겨주기: 그 회원의 프로필 줄을 지우고 이 프로필을 붙임 (playerId 그대로).
	 * 이미 저장한 프로필이면 overwrite 일 때만 지움, 아니면 409 PROFILE_ALREADY_SAVED (#138).
	 * 신고로 숨겨진 프로필은 덮어쓰기 불가 409 PROFILE_HIDDEN, 닉네임이 다른 회원과 겹치면 409 NICKNAME_TAKEN
	 */
	@Transactional
	public Handed managedHandover(UUID id, UUID userId, boolean overwrite) {
		PlayerData p = players.lockManaged(id).orElseThrow(ApiException::notFound);
		PlayerData old = players.findByUserId(userId).orElse(null);
		boolean saved = old != null && old.firstSavedAt != null;
		if (saved && !overwrite) {
			throw new ApiException(HttpStatus.CONFLICT, "PROFILE_ALREADY_SAVED",
					"그 회원이 이미 프로필을 저장해서 넘겨줄 수 없습니다");
		}
		if (saved && old.hiddenAt != null) {
			throw new ApiException(HttpStatus.CONFLICT, "PROFILE_HIDDEN",
					"그 회원의 프로필이 신고로 숨겨져 있어 덮어쓸 수 없습니다");
		}
		try {
			players.attach(p.id, userId, old == null ? null : old.id);
		}
		catch (DuplicateKeyException e) {
			throw nicknameTaken();
		}
		return new Handed(p.nickname, saved);
	}

	private ManagedPlayer managed(PlayerData p) {
		return new ManagedPlayer(toProfile(p, null, true), p.permissionNote, p.createdAt);
	}

	private static String permissionNote(Map<String, Object> body) {
		String note = text(body, "permissionNote", 500);
		if (note == null) {
			throw invalid("허락받은 곳 · 날짜를 허락 메모(permissionNote)에 적어 주세요");
		}
		return note;
	}

	/**
	 * 보낸 키만 바꾸고 저장. uploader = 새 사진을 올렸어야 하는 사람 (본인 · 대신 등록한 관리자),
	 * null = 관리자 회원 수정 (사진은 지우기만)
	 */
	private void save(PlayerData p, Map<String, Object> body, UUID uploader) {
		String oldGame = p.game;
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
		if (body.containsKey("rankPoints")) p.rankPoints = rankPoints(body.get("rankPoints"));
		if (body.containsKey("rankServer")) p.rankServer = text(body, "rankServer", 10);
		if (body.containsKey("subTiers")) p.subTiers = items(body, "subTiers", SubTier[].class);
		if (body.containsKey("staffPosition")) p.staffPosition = text(body, "staffPosition", 30);
		if (body.containsKey("staffCareer")) p.staffCareer = text(body, "staffCareer", 100);
		if (body.containsKey("staffNote")) p.staffNote = text(body, "staffNote", 300);
		if (body.containsKey("picks")) p.picks = text(body, "picks", 100); // 예전 웹 (#163 전) — 다음 자동 갱신 때 옮김
		if (body.containsKey("characters")) {
			p.characters = pickCharacters(body.get("characters"), p.game);
		}
		else if (!Objects.equals(oldGame, p.game)) {
			// 게임이 바뀌면 그 게임 캐릭터가 아님. 아직 안 옮긴 예전 글(null)은 새 게임 목록으로 옮기게 그대로 둠
			p.characters = p.characters == null ? null : new ArrayList<>();
		}
		else if (p.characters != null && !p.characters.isEmpty()) {
			p.characters = activeOnly(p.game, p.characters); // 관리자가 지운 캐릭터는 저장할 때 빠짐
		}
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
		if (body.containsKey("bio")) {
			// 편집기 HTML 정리 · 보이는 글자 수 (#136). 태그 포함 전체 길이는 RichText 가 따로 막음
			p.bio = RichText.clean(text(body, "bio", Integer.MAX_VALUE), 2000, "bio");
		}
		if (body.containsKey("teamHistory")) p.teamHistory = items(body, "teamHistory", TeamHistoryEntry[].class);
		if (body.containsKey("awards")) p.awards = items(body, "awards", PlayerAward[].class);
		if (body.containsKey("links")) p.links = items(body, "links", PlayerLink[].class);
		if (body.containsKey("avatarUrl")) {
			p.avatarUrl = uploadUrl(body, "avatarUrl", "AVATAR", p.avatarUrl, uploader);
		}
		if (body.containsKey("highlightThumbUrl")) {
			p.highlightThumbUrl = uploadUrl(body, "highlightThumbUrl", "HIGHLIGHT", p.highlightThumbUrl, uploader);
		}
		if (body.containsKey("openToOffers")) {
			if (!(body.get("openToOffers") instanceof Boolean on)) {
				throw invalid("openToOffers 는 true · false 입니다");
			}
			p.openToOffers = on;
		}
		p.subPositions = subPositions(p.position, p.subPositions);
		rank(p);
		// playerId · views · updatedAt · isNew · clan · discord · managed 는 보내도 무시 (contact · permissionNote 는 대신 등록에서)

		if (p.managed && p.birthYear != null && Year.now(ZoneOffset.UTC).getValue() - p.birthYear < MIN_AGE) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "UNDER_14", "만 14세 미만은 대신 등록할 수 없습니다");
		}
		check(p);
		p.listed = isComplete(p);
		try {
			players.update(p);
		}
		catch (DuplicateKeyException e) {
			throw nicknameTaken();
		}
		translations.enqueue(Target.PLAYER, p.id); // 소개 · 스태프 메모 자동 영어 번역 (#199, 바뀐 칸만)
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
		boolean canSeeContact = owner || (viewer != null && p.openToOffers);
		String discord = null;
		if (canSeeContact && p.userId != null) {
			discord = players.discordHandle(p.userId).orElse(null);
		}
		List<GameCharacter> chars = resolve(p, p.game == null || p.characters == null || p.characters.isEmpty()
				? Map.of() : characterMap(p.game, p.characters));
		return new PlayerProfile(p.id.toString(), p.nickname, p.realName, p.birthYear,
				p.game == null ? null : Game.valueOf(p.game).label(), p.roles,
				p.position, p.subPositions, p.currentTier, p.tierDivision, p.rankPoints, p.rankServer, p.subTiers,
				p.staffPosition, p.staffCareer, p.staffNote, picksText(p, chars), chars, p.peakTier,
				p.level, p.region == null ? null : Region.valueOf(p.region).label(), p.career, p.bio,
				p.teamHistory, p.awards, p.links, p.avatarUrl, p.highlightThumbUrl,
				p.openToOffers, discord, p.views, p.updatedAt,
				p.firstSavedAt == null ? Boolean.TRUE : null,
				p.userId == null ? null : players.clanBadge(p.userId, p.game).orElse(null),
				p.managed ? Boolean.TRUE : null, p.managed && canSeeContact ? p.contact : null);
	}

	// ─────────── 주요 요원 · 영웅 · 챔피언 (#163) ───────────

	/** PATCH characters: 그 게임 목록의 id 최대 3개 (겹치면 한 번). 없는 id → 400 INVALID_CHARACTER, 지운 캐릭터는 조용히 뺌 */
	private List<String> pickCharacters(Object value, String game) {
		if (value == null) {
			return new ArrayList<>();
		}
		if (!(value instanceof List<?> list) || list.stream().anyMatch(v -> !(v instanceof String))) {
			throw invalid("characters 는 캐릭터 id 목록입니다");
		}
		LinkedHashSet<String> ids = new LinkedHashSet<>();
		list.forEach(v -> ids.add(((String) v).trim()));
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

	private List<String> activeOnly(String game, List<String> ids) {
		if (game == null) {
			return new ArrayList<>();
		}
		Map<String, CharacterRepository.Row> rows = characterMap(game, ids);
		return new ArrayList<>(ids.stream().filter(id -> rows.containsKey(id) && !rows.get(id).deleted()).toList());
	}

	/** slug → 캐릭터 (지운 것 포함) */
	private Map<String, CharacterRepository.Row> characterMap(String game, java.util.Collection<String> ids) {
		Map<String, CharacterRepository.Row> out = new HashMap<>();
		characters.findAll(game, ids).forEach(r -> out.put(r.slug(), r));
		return out;
	}

	/** 그 게임 전체 (선수 찾기 목록용) */
	private Map<String, CharacterRepository.Row> characterMap(String game) {
		Map<String, CharacterRepository.Row> out = new HashMap<>();
		if (game != null) {
			characters.all(game).forEach(r -> out.put(r.slug(), r));
		}
		return out;
	}

	/** 고른 순서대로. 지운 캐릭터도 보여 줌 (저장할 때 빠짐), 목록에 아예 없는 id 는 뺌 */
	private static List<GameCharacter> resolve(PlayerData p, Map<String, CharacterRepository.Row> rows) {
		if (p.characters == null) {
			return List.of();
		}
		return p.characters.stream().map(rows::get).filter(Objects::nonNull)
				.map(r -> new GameCharacter(r.slug(), r.nameKo(), r.nameEn(), null)).toList();
	}

	/** 예전 표시용 picks: 옮긴 프로필은 "키리코 · 아나", 아직 안 옮긴 건 예전 글 그대로 */
	private static String picksText(PlayerData p, List<GameCharacter> chars) {
		if (p.characters == null) {
			return p.picks;
		}
		return chars.isEmpty() ? null : String.join(" · ", chars.stream().map(GameCharacter::name).toList());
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

	/** 사진 url: 그대로면 통과, 바뀌었으면 uploader 가 이 용도로 올린 공개 파일인지 확인. uploader 없음(관리자 회원 수정) = 지우기만 */
	private String uploadUrl(Map<String, Object> body, String key, String purpose, String current, UUID uploader) {
		String url = text(body, key, 500);
		if (url == null || url.equals(current)) {
			return url;
		}
		if (uploader == null) {
			throw adminImageDeleteOnly();
		}
		String prefix = storage.publicUrl("");
		boolean ok = url.startsWith(prefix) && players.ownsUpload(uploader, purpose, url.substring(prefix.length()));
		if (!ok) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD", "직접 올린 사진만 쓸 수 있습니다");
		}
		return url;
	}

	/**
	 * 가능 포지션(겸용, #128) 정리 — "감시자, 전략가" · "감시자·전략가" 도 받아서 "감시자 · 전략가" 로 저장.
	 * 빈 칸 · 겹친 값 · 주 포지션과 같은 값은 뺍니다. 남는 게 없으면 null.
	 */
	static String subPositions(String position, String raw) {
		if (raw == null) {
			return null;
		}
		var out = new java.util.LinkedHashSet<String>();
		for (String s : raw.split("[·,]")) {
			String t = s.strip();
			if (!t.isEmpty() && !t.equals(position)) {
				out.add(t);
			}
		}
		return out.isEmpty() ? null : String.join(" · ", out);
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

	// ─────────── 랭크 점수 · 서버 (#187) ───────────

	/** 점수(RR · LP)를 받는 티어. 다른 티어 · 오버워치는 점수를 저장하지 않음 */
	private static final Map<String, Set<String>> POINT_TIERS = Map.of(
			"VAL", Set.of("불멸", "레디언트"),
			"LOL", Set.of("마스터", "그랜드마스터", "챌린저"));

	/** 게임마다 고를 수 있는 랭크 서버. 오버워치는 서버가 하나라 없음 */
	private static final Map<String, Set<String>> RANK_SERVERS = Map.of(
			"VAL", Set.of("KR", "AP"),
			"LOL", Set.of("KR", "OTHER"));

	/**
	 * 저장 전에 정리: 서버가 그 게임 값이 아니면 400, 오버워치 · 게임 없음이면 서버를 비움.
	 * 점수는 점수 받는 티어(선수 역할)일 때만 남김 — 티어를 내리거나 게임을 바꾸면 조용히 비움
	 */
	static void rank(PlayerData p) {
		Set<String> servers = p.game == null ? null : RANK_SERVERS.get(p.game);
		if (servers == null) {
			p.rankServer = null;
		}
		else if (p.rankServer != null && !servers.contains(p.rankServer)) {
			throw invalid("랭크 서버(rankServer)는 " + String.join(" · ", servers.stream().sorted().toList()) + " 중 하나입니다");
		}
		Set<String> tiers = p.game == null ? null : POINT_TIERS.get(p.game);
		if (tiers == null || p.currentTier == null || !tiers.contains(p.currentTier)
				|| p.roles == null || !p.roles.contains("PLAYER")) {
			p.rankPoints = null;
		}
	}

	private static Integer rankPoints(Object v) {
		if (v == null) {
			return null;
		}
		if (!(v instanceof Number n) || n.doubleValue() != n.intValue() || n.intValue() < 0 || n.intValue() > 9999) {
			throw invalid("랭크 점수(rankPoints)는 0~9999 정수입니다");
		}
		return n.intValue();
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
