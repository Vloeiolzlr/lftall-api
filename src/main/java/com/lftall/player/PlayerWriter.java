package com.lftall.player;

import static com.lftall.common.error.ApiException.invalid;

import java.time.Year;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Level;
import com.lftall.common.Codes.Region;
import com.lftall.common.Patch;
import com.lftall.common.error.ApiException;
import com.lftall.common.text.RichText;
import com.lftall.player.PlayerDtos.PlayerAward;
import com.lftall.player.PlayerDtos.PlayerLink;
import com.lftall.player.PlayerDtos.PlayerPatch;
import com.lftall.player.PlayerDtos.SubTier;
import com.lftall.player.PlayerDtos.TeamHistoryEntry;
import com.lftall.player.PlayerRepository.PlayerData;
import com.lftall.upload.FileStorage;
import com.lftall.translate.TranslationRepository.Target;
import com.lftall.translate.TranslationService;

/**
 * 선수 프로필 저장 규칙 — 회원 PATCH · 관리자 회원 수정 (#100) · 대신 등록 (#126) 이 같이 씀.
 * 보낸 키만 바꾸고, null · 빈 문자열은 지움. 사진 url 은 그 사람이 그 용도로 올린 파일이어야 함 (관리자 회원 수정은 지우기만).
 * 대신 등록 프로필은 태어난 해로 14세 미만이 분명하면 400 UNDER_14
 */
@Component
class PlayerWriter {

	private static final int MIN_AGE = 14; // 대신 등록할 수 있는 나이 (14세 미만은 법정대리인 동의 필요)

	private final PlayerRepository players;
	private final PlayerCharacters chars;
	private final FileStorage storage;
	private final TranslationService translations;

	PlayerWriter(PlayerRepository players, PlayerCharacters chars, FileStorage storage, TranslationService translations) {
		this.players = players;
		this.chars = chars;
		this.storage = storage;
		this.translations = translations;
	}

	/**
	 * 보낸 키만 바꾸고 저장. uploader = 새 사진을 올렸어야 하는 사람 (본인 · 대신 등록한 관리자),
	 * null = 관리자 회원 수정 (사진은 지우기만)
	 */
	void save(PlayerData p, PlayerPatch b, UUID uploader) {
		String oldGame = p.game;
		Patch.ifSent(b.nickname(), v -> {
			String nick = text(v);
			if (nick == null) {
				throw invalid("닉네임을 입력해 주세요");
			}
			if (players.nicknameTaken(nick, p.id)) {
				throw nicknameTaken();
			}
			p.nickname = nick;
		});
		Patch.ifSent(b.realName(), v -> p.realName = text(v));
		Patch.ifSent(b.birthYear(), v -> p.birthYear = v);
		Patch.ifSent(b.gameTitle(), v -> p.game = text(v) == null ? null
				: Game.parse(text(v)).orElseThrow(() -> invalid("게임(gameTitle)을 확인해 주세요")).name());
		Patch.ifSent(b.roles(), v -> p.roles = roles(v));
		Patch.ifSent(b.position(), v -> p.position = text(v));
		Patch.ifSent(b.subPositions(), v -> p.subPositions = text(v));
		Patch.ifSent(b.currentTier(), v -> p.currentTier = text(v));
		Patch.ifSent(b.tierDivision(), v -> p.tierDivision = text(v));
		Patch.ifSent(b.rankPoints(), v -> p.rankPoints = v);
		Patch.ifSent(b.rankServer(), v -> p.rankServer = text(v));
		Patch.ifSent(b.subTiers(), v -> p.subTiers = items(v, "subTiers"));
		Patch.ifSent(b.staffPosition(), v -> p.staffPosition = text(v));
		Patch.ifSent(b.staffCareer(), v -> p.staffCareer = text(v));
		Patch.ifSent(b.staffNote(), v -> p.staffNote = text(v));
		Patch.ifSent(b.picks(), v -> p.picks = text(v)); // 예전 웹 (#163 전) — 다음 자동 갱신 때 옮김
		if (Patch.sent(b.characters())) {
			p.characters = chars.pickCharacters(b.characters().value(), p.game);
		}
		else if (!Objects.equals(oldGame, p.game)) {
			// 게임이 바뀌면 그 게임 캐릭터가 아님. 아직 안 옮긴 예전 글(null)은 새 게임 목록으로 옮기게 그대로 둠
			p.characters = p.characters == null ? null : new ArrayList<>();
		}
		else if (p.characters != null && !p.characters.isEmpty()) {
			p.characters = chars.activeOnly(p.game, p.characters); // 관리자가 지운 캐릭터는 저장할 때 빠짐
		}
		Patch.ifSent(b.peakTier(), v -> p.peakTier = text(v));
		Patch.ifSent(b.level(), v -> {
			String level = text(v);
			if (level != null && !Level.valid(level)) {
				throw invalid("레벨(level)은 PRO · AMATEUR 중 하나입니다");
			}
			p.level = level;
		});
		Patch.ifSent(b.region(), v -> p.region = text(v) == null ? null
				: Region.parse(text(v)).orElseThrow(() -> invalid("지역(region)을 확인해 주세요")).name());
		Patch.ifSent(b.career(), v -> p.career = text(v));
		// 편집기 HTML 정리 · 보이는 글자 수 (#136). 태그 포함 전체 길이는 RichText 가 따로 막음
		Patch.ifSent(b.bio(), v -> p.bio = RichText.clean(text(v), 2000, "bio"));
		Patch.ifSent(b.teamHistory(), v -> p.teamHistory = items(v, "teamHistory"));
		Patch.ifSent(b.awards(), v -> p.awards = items(v, "awards"));
		Patch.ifSent(b.links(), v -> p.links = items(v, "links"));
		Patch.ifSent(b.avatarUrl(), v -> p.avatarUrl = uploadUrl(v, "AVATAR", p.avatarUrl, uploader));
		Patch.ifSent(b.highlightThumbUrl(),
				v -> p.highlightThumbUrl = uploadUrl(v, "HIGHLIGHT", p.highlightThumbUrl, uploader));
		Patch.ifSent(b.openToOffers(), v -> {
			if (v == null) {
				throw invalid("openToOffers 는 true · false 입니다");
			}
			p.openToOffers = v;
		});
		p.subPositions = subPositions(p.position, p.subPositions);
		rank(p);
		// contact · permissionNote · ageConfirmed 는 대신 등록에서만 씀 (managedCreate · managedUpdate)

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

	/** 사진 url: 그대로면 통과, 바뀌었으면 uploader 가 이 용도로 올린 공개 파일인지 확인. uploader 없음(관리자 회원 수정) = 지우기만 */
	private String uploadUrl(String value, String purpose, String current, UUID uploader) {
		String url = text(value);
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

	/** 앞뒤 공백을 지우고, 빈 글자는 null (= 지움). 길이는 PlayerPatch 의 @Size 가 봄 */
	static String text(String v) {
		if (v == null) {
			return null;
		}
		String t = v.strip();
		return t.isEmpty() ? null : t;
	}

	/** 보낸 칸의 글자 (안 보냈으면 null) */
	static String text(Patch<String> v) {
		return v == null ? null : text(v.value());
	}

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

	private static List<String> roles(List<String> list) {
		if (list == null || list.isEmpty()) {
			throw invalid("roles 는 PLAYER · STAFF 중 하나 이상입니다");
		}
		var set = new LinkedHashSet<String>();
		for (String r : list) {
			if (!"PLAYER".equals(r) && !"STAFF".equals(r)) {
				throw invalid("roles 는 PLAYER · STAFF 중 하나 이상입니다");
			}
			set.add(r);
		}
		return new ArrayList<>(set);
	}

	/** 목록 칸 (null 이면 빈 목록). 개수는 PlayerPatch 의 @Size 가 봄 */
	private static <T> List<T> items(List<T> v, String key) {
		if (v == null) {
			return new ArrayList<>();
		}
		if (v.contains(null)) {
			throw invalid(key + " 값을 확인해 주세요");
		}
		return new ArrayList<>(v);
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

	static ApiException adminImageDeleteOnly() {
		return new ApiException(HttpStatus.BAD_REQUEST, "ADMIN_IMAGE_DELETE_ONLY", "관리자는 사진을 지우기만 할 수 있습니다");
	}

	static ApiException nicknameTaken() {
		return new ApiException(HttpStatus.CONFLICT, "NICKNAME_TAKEN", "이미 쓰고 있는 닉네임입니다");
	}

}
