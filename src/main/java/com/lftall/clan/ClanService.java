package com.lftall.clan;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.clan.ClanDtos.ClanDivision;
import com.lftall.clan.ClanDtos.ClanForm;
import com.lftall.clan.ClanDtos.ClanMatch;
import com.lftall.clan.ClanDtos.ClanMember;
import com.lftall.clan.ClanDtos.ClanProfile;
import com.lftall.clan.ClanDtos.DiscordServerCheck;
import com.lftall.clan.ClanDtos.DivisionForm;
import com.lftall.clan.ClanDtos.DivisionRecruit;
import com.lftall.clan.ClanDtos.ListClan;
import com.lftall.clan.ClanDtos.ListTeam;
import com.lftall.clan.ClanDtos.ManagedClanForm;
import com.lftall.clan.ClanDtos.Opponent;
import com.lftall.clan.ClanDtos.Rank;
import com.lftall.clan.ClanDtos.Record;
import com.lftall.clan.ClanDtos.Recruiting;
import com.lftall.clan.ClanRepository.ClanRow;
import com.lftall.clan.ClanRepository.MatchRow;
import com.lftall.clan.ClanRepository.MemberRow;
import com.lftall.clan.ClanRepository.Player;
import com.lftall.clan.ClanRepository.TeamMemberRow;
import com.lftall.clan.ClanRepository.TeamRow;
import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;
import com.lftall.discord.DiscordLinkRepository;
import com.lftall.upload.FileStorage;
import com.lftall.war.WarRules;

import tools.jackson.databind.json.JsonMapper;

/**
 * 클랜 등록 · 찾기 · 프로필 (2026-10-12 결정, #17)
 * - 디스코드 확인은 DiscordServerChecker (봇). 등록 때도 다시 확인
 * - 등록은 선수(PLAYER)만 · PENDING 으로 생성 · 클랜장은 clan_members(LEADER) + 모든 게임 팀 명단에 들어감
 *   (포지션 · 티어는 선수 프로필의 대표 게임이면 거기서, 아니면 빈 값)
 * - 한 사람이 관리하는 클랜은 1곳 (심사 중 · 인증 클랜의 클랜장 · 운영진이면 409 ALREADY_CLAN_STAFF)
 * - 게임마다 클랜 1곳 (409 ALREADY_IN_CLAN_GAME)
 * - 목록은 인증 클랜만, 심사 중 · 반려 클랜 프로필은 클랜장 말고 404
 * - 클랜대전 전이라 레이팅 1000 · 2부 · 순위 0/0 · 경기 기록 [] (클랜대전 단계에서 채움)
 * - 관리자 심사(승인 · 반려)는 6단계
 * - 가입 신청은 ClanJoinService (#19) — 프로필 requests 는 클랜장 · 운영진에게 대기 신청
 * - 운영자가 대신 만든 미가입 클랜 (#112): 관리자만 만들기 · 고치기 (managedCreate · managedUpdate). 클랜장 · 디스코드 확인 없이
 *   바로 목록에 보임 (managed: true, 인증 표시 없음), 게임 팀은 MANAGED (레이팅 0 · 리그 null · 랭킹 · 대전 제외),
 *   가입은 externalJoinUrl 로만. 태그는 찜하지 않음 (진짜 클랜이 같은 태그로 가입 가능)
 * - 로고 (#118): 클랜장(등록 · 설정) · 대신 만든 클랜은 그 관리자가 CLAN_LOGO 로 올린 파일만 (400 INVALID_UPLOAD). 없으면 응답에서 빠짐
 */
@Service
public class ClanService {

	private static final Set<String> SERVERS = Set.of("KR", "ASIA", "NA");
	private static final String PLACING = "배치 중";
	private static final int PLACEMENT_GAMES = 5;
	private static final int MATCHES_PER_TEAM = 20;
	private static final String MANAGED = "MANAGED";

	private final ClanRepository clans;
	private final DiscordServerChecker discord;
	private final DiscordLinkRepository invites;
	private final ClanJoinService joins;
	private final JsonMapper json;
	private final FileStorage storage;

	public ClanService(ClanRepository clans, DiscordServerChecker discord, DiscordLinkRepository invites,
			ClanJoinService joins, JsonMapper json, FileStorage storage) {
		this.storage = storage;
		this.invites = invites;
		this.clans = clans;
		this.discord = discord;
		this.joins = joins;
		this.json = json;
	}

	/**
	 * GET /api/clans/discord/verify — 봇이 들어간 서버의 정보 · 조건.
	 * 서버는 30분 안에 이 회원이 봇을 초대한 곳 (봇 초대 콜백이 기록). ?serverId= 를 주면 그 서버 (가짜 디스코드 · 테스트용)
	 */
	public DiscordServerCheck verifyDiscord(AuthSession viewer, String serverId) {
		requirePlayer(viewer);
		String id = strip(serverId);
		if (id == null) {
			id = invites.recentInvite(viewer.userId()).orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST,
					"DISCORD_NOT_INVITED", "디스코드 서버에 봇을 먼저 초대해 주세요"));
		}
		return discord.check(id, viewer.userId()).orElseThrow(ClanService::serverNotFound);
	}

	/** POST /api/clans — 심사 대기(PENDING)로 생성 */
	@Transactional
	public String create(AuthSession viewer, ClanForm f) {
		requirePlayer(viewer);
		if (f == null) {
			throw invalid("클랜 정보를 보내 주세요");
		}
		String name = need(f.name(), 30, "클랜 이름(name)");
		String tag = strip(f.tag());
		if (tag == null || !tag.matches("^[A-Za-z0-9]{2,5}$")) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CLAN_TAG", "태그는 영문 · 숫자 2~5자입니다");
		}
		String intro = max(f.intro(), 500, "intro");
		List<DivisionForm> divisions = divisions(f.divisions());
		String serverId = strip(f.discordServerId());
		if (serverId == null) {
			throw invalid("디스코드 서버(discordServerId)를 보내 주세요");
		}

		UUID me = viewer.userId();
		String logoUrl = logo(f.logoUrl(), null, me);
		if (clans.isClanStaff(me)) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_CLAN_STAFF", "이미 클랜장이나 운영진인 클랜이 있습니다");
		}
		for (DivisionForm d : divisions) {
			if (clans.inClanGame(me, d.game())) {
				throw inClanGame();
			}
		}
		if (clans.tagTaken(tag)) {
			throw tagTaken();
		}
		if (clans.discordBlocked(serverId)) {
			throw new ApiException(HttpStatus.CONFLICT, "DISCORD_SERVER_BLOCKED", "이 디스코드 서버로는 다시 신청할 수 없습니다");
		}
		if (clans.discordTaken(serverId)) {
			throw discordTaken();
		}
		DiscordServerCheck check = discord.check(serverId, me).orElseThrow(ClanService::serverNotFound);
		if (!check.passes()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "DISCORD_CHECK_FAILED", "디스코드 서버 조건을 만족하지 않습니다");
		}

		Player leader = clans.player(me).orElseThrow(ClanService::notPlayer);
		try {
			UUID clanId = clans.insertClan(tag, name, intro == null ? "" : intro, serverId, me, logoUrl);
			clans.insertMember(clanId, me, "LEADER");
			var teams = new ArrayList<Map<String, Object>>();
			for (DivisionForm d : divisions) {
				UUID teamId = clans.insertTeam(clanId, d.game(), d.server(), me);
				boolean mainGame = d.game().equals(leader.game());
				String position = mainGame && leader.position() != null ? leader.position() : "";
				String tier = mainGame && leader.tier() != null ? leader.tier() : "";
				clans.insertTeamMember(teamId, clanId, d.game(), me, position, tier);
				var team = new LinkedHashMap<String, Object>(); // ClanTeamApplication
				team.put("game", Game.valueOf(d.game()).label());
				team.put("server", d.server());
				team.put("lead", leader.nickname());
				team.put("members", 1);
				team.put("roster", List.of(List.of(leader.nickname(), position, tier)));
				teams.add(team);
			}
			clans.insertReview(clanId, json.writeValueAsString(teams), json.writeValueAsString(check), me);
			return clanId.toString();
		}
		catch (DuplicateKeyException e) { // 확인과 저장 사이에 다른 사람이 먼저 씀
			String m = String.valueOf(e.getMessage());
			if (m.contains("uq_clans_tag")) {
				throw tagTaken();
			}
			if (m.contains("uq_clans_discord")) {
				throw discordTaken();
			}
			throw inClanGame();
		}
	}

	/** GET /api/clans?game=&server=&league=&recruiting=&q=&sort= — 인증 클랜만 */
	@Transactional(readOnly = true)
	public List<ListClan> list(String game, String server, String league, String recruiting, String q,
			String sort) {
		String g = strip(game) == null || "all".equals(game) ? null
				: Game.parse(game).orElseThrow(() -> invalid("game 을 확인해 주세요")).name();
		String s = strip(server) == null || "all".equals(server) ? null : server.strip();
		String l = strip(league) == null || "all".equals(league) ? null : league.strip();
		boolean onlyRecruiting = "true".equalsIgnoreCase(strip(recruiting));
		String query = strip(q) == null ? null : q.strip().toLowerCase();

		Map<UUID, List<TeamRow>> teamsByClan = new HashMap<>();
		for (TeamRow t : clans.activeTeamsOfApproved()) {
			teamsByClan.computeIfAbsent(t.clanId(), k -> new ArrayList<>()).add(t);
		}
		Map<UUID, Integer> memberCounts = clans.memberCountsOfApproved();
		Predicate<TeamRow> teamMatches = t -> (g == null || g.equals(t.game()))
				&& (s == null || s.equals(t.server())) && (l == null || l.equals(league(t)))
				&& (!onlyRecruiting || t.recruitOpen());
		boolean teamFilter = g != null || s != null || l != null || onlyRecruiting;

		record Row(ListClan clan, int bestRating) {
		}
		var rows = new ArrayList<Row>();
		Instant now = Instant.now();
		for (ClanRow c : clans.findApproved()) {
			List<TeamRow> teams = teamsByClan.getOrDefault(c.id(), List.of());
			List<TeamRow> matched = teams.stream().filter(teamMatches).toList();
			if (teamFilter && matched.isEmpty()) {
				continue;
			}
			if (query != null && !c.name().toLowerCase().contains(query) && !c.tag().toLowerCase().contains(query)) {
				continue;
			}
			int best = (teamFilter ? matched : teams).stream().mapToInt(ClanService::rating).max().orElse(0);
			int hours = (int) Math.max(0, Duration.between(c.activeAt(), now).toHours());
			rows.add(new Row(new ListClan(c.id().toString(), c.tag(), c.name(), c.intro(),
					memberCounts.getOrDefault(c.id(), 0), hours, teams.stream().map(this::listTeam).toList(),
					c.managed() ? true : null, c.logoUrl()), best));
		}

		Comparator<Row> order = switch (strip(sort) == null ? "rating" : sort.strip()) {
			case "active" -> Comparator.comparingInt((Row r) -> r.clan().activeHours());
			case "members" -> Comparator.comparingInt((Row r) -> r.clan().members()).reversed();
			case "rating" -> Comparator.comparingInt(Row::bestRating).reversed();
			default -> throw invalid("sort 는 rating · active · members 중 하나입니다");
		};
		return rows.stream().sorted(order.thenComparing(r -> r.clan().tag())).map(Row::clan).toList();
	}

	/** GET /api/clans/{id} — 보는 사람에 따라 discordInvite · requests · myRequestPending 이 다름 */
	@Transactional(readOnly = true)
	public ClanProfile get(String id, AuthSession viewer) {
		UUID clanId;
		try {
			clanId = UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
		ClanRow c = clans.findById(clanId).orElseThrow(ApiException::notFound);
		boolean leader = viewer != null && viewer.userId().equals(c.leaderUserId());
		boolean visible = "APPROVED".equals(c.status())
				|| (leader && ("PENDING".equals(c.status()) || "REJECTED".equals(c.status())));
		if (!visible) {
			throw ApiException.notFound();
		}
		Optional<String> myRole = viewer == null ? Optional.empty() : clans.roleOf(clanId, viewer.userId());

		List<TeamRow> teams = clans.teams(clanId);
		TeamRow main = teams.getFirst(); // 등록할 때 1개 이상 만듦
		List<MemberRow> members = clans.members(clanId);
		Map<UUID, List<TeamMemberRow>> rosterByUser = new HashMap<>();
		for (TeamMemberRow tm : clans.teamMembers(clanId)) {
			rosterByUser.computeIfAbsent(tm.userId(), k -> new ArrayList<>()).add(tm);
		}

		String leaderName = members.stream().filter(m -> "LEADER".equals(m.role())).map(MemberRow::nickname)
			.findFirst().orElse("");
		var memberList = members.stream().map(m -> member(m, rosterByUser.getOrDefault(m.userId(), List.of()), main))
			.toList();
		var divisions = teams.stream()
			.map(t -> new ClanDivision(Game.valueOf(t.game()).label(), t.server(),
					t.leadPlayerId() == null ? null : t.leadPlayerId().toString(), rating(t), league(t), new DivisionRecruit(t.recruitOpen(), t.recruitWant(), orEmpty(t.recruitMinTier())),
					new Record(t.wins(), t.losses()), null))
			.toList();
		var matches = clans.matches(clanId, MATCHES_PER_TEAM).stream().map(ClanService::match).toList();
		var recruiting = new Recruiting(main.recruitOpen(), main.recruitWant(), orEmpty(main.recruitMinTier()),
				orEmpty(c.recruitResponse()), clans.openRecruitId(clanId).map(UUID::toString).orElse(null));

		boolean staff = myRole.filter(r -> !"MEMBER".equals(r)).isPresent();
		Boolean myRequestPending = viewer != null && viewer.role() == User.Role.PLAYER && myRole.isEmpty()
				&& !c.managed() ? clans.joinPending(clanId, viewer.userId()) : null;
		int foundedYear = c.foundedYear() != null ? c.foundedYear() : c.createdAt().atZone(ZoneOffset.UTC).getYear();

		return new ClanProfile(c.id().toString(), c.tag(), c.name(), Game.valueOf(main.game()).label(),
				main.server(), "APPROVED".equals(c.status()) && !c.managed(), foundedYear, c.intro(),
				orEmpty(c.about()), rating(main), 2, new Rank(0, 0), new Record(main.wins(), main.losses()), orEmpty(c.schedule()),
				orEmpty(c.voice()), leaderName, myRole.isPresent() ? c.discordInvite() : null, recruiting, memberList,
				divisions, matches, staff ? joins.pending(clanId) : null, myRequestPending, c.managed() ? true : null,
				c.managed() ? c.externalJoinUrl() : null, c.logoUrl());
	}

	// ─────────── 대신 만든 클랜 (#112, 관리자만 — 권한 확인은 admin.ManagedController) ───────────

	/** 대신 만든 클랜 전부 (최근 만든 순) — 비로그인 시점의 프로필 */
	@Transactional(readOnly = true)
	public List<ClanProfile> managedList() {
		return clans.findManaged().stream().map(c -> get(c.id().toString(), null)).toList();
	}

	/** 대신 만든 클랜 만들기 → clanId. 클랜 등록 폼과 같은 검사 (이름 · 태그 · 소개 · 게임 팀) + 가입 링크 · 로고 */
	@Transactional
	public String managedCreate(ManagedClanForm f, UUID adminUserId) {
		ManagedClanForm v = managedForm(f);
		UUID id = clans.insertManagedClan(v.tag(), v.name(), v.intro(), v.externalJoinUrl(),
				logo(v.logoUrl(), null, adminUserId));
		clans.replaceManagedTeams(id, gameServers(v.divisions()));
		return id.toString();
	}

	/** 대신 만든 클랜 고치기 (보낸 값으로 통째로, 로고만 안 보내면 그대로). 일반 클랜이면 404 */
	@Transactional
	public ClanProfile managedUpdate(UUID clanId, ManagedClanForm f, UUID adminUserId) {
		ClanRow c = clans.findById(clanId).filter(ClanRow::managed).orElseThrow(ApiException::notFound);
		ManagedClanForm v = managedForm(f);
		clans.updateManagedClan(c.id(), v.tag(), v.name(), v.intro(), v.externalJoinUrl(),
				logo(v.logoUrl(), c.logoUrl(), adminUserId));
		clans.replaceManagedTeams(c.id(), gameServers(v.divisions()));
		return get(c.id().toString(), null);
	}

	// ─────────── 안쪽 ───────────

	private ListTeam listTeam(TeamRow t) {
		boolean managed = MANAGED.equals(t.status());
		return new ListTeam(Game.valueOf(t.game()).label(), t.server(), rating(t), t.wins(), t.losses(),
				t.recruitOpen() ? t.recruitWant() : null, !managed && t.placementPlayed() < PLACEMENT_GAMES, league(t));
	}

	/** 대신 만든 클랜 폼 검사 · 정리 (게임 · 서버는 코드로) */
	private static ManagedClanForm managedForm(ManagedClanForm f) {
		if (f == null) {
			throw invalid("클랜 정보를 보내 주세요");
		}
		String name = need(f.name(), 30, "클랜 이름(name)");
		String tag = strip(f.tag());
		if (tag == null || !tag.matches("^[A-Za-z0-9]{2,5}$")) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CLAN_TAG", "태그는 영문 · 숫자 2~5자입니다");
		}
		String intro = max(f.intro(), 500, "intro");
		String url = need(f.externalJoinUrl(), 500, "가입 링크(externalJoinUrl)");
		if (!url.matches("(?i)^https?://\\S+$")) {
			throw invalid("가입 링크(externalJoinUrl)는 http(s) 주소여야 합니다 (디스코드 초대 · 카카오톡 오픈채팅 등)");
		}
		return new ManagedClanForm(name, tag, intro == null ? "" : intro, divisions(f.divisions()), url, f.logoUrl());
	}

	/**
	 * 로고 (#118): null(안 보냄)이면 그대로, "" 이면 지움, 바뀌었으면 이 회원이 CLAN_LOGO 로 올린 공개 파일인지 확인.
	 * 클랜 설정(ClanManageService)도 씀
	 */
	String logo(String url, String current, UUID userId) {
		if (url == null) {
			return current;
		}
		String u = max(url, 500, "logoUrl");
		if (u == null || u.equals(current)) {
			return u;
		}
		String prefix = storage.publicUrl("");
		if (!u.startsWith(prefix) || !clans.ownsPublicUpload(userId, "CLAN_LOGO", u.substring(prefix.length()))) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD", "직접 올린 로고만 쓸 수 있습니다");
		}
		return u;
	}

	private static List<String[]> gameServers(List<DivisionForm> divisions) {
		return divisions.stream().map(d -> new String[] { d.game(), d.server() }).toList();
	}

	/** 대신 만든 클랜 팀은 레이팅이 없음 (0) */
	private static int rating(TeamRow t) {
		return MANAGED.equals(t.status()) ? 0 : t.rating();
	}

	/** 클랜원 한 줄: position · tier · matches 는 대표 팀 기준, games 는 팀별 [포지션, 티어] */
	private static ClanMember member(MemberRow m, List<TeamMemberRow> roster, TeamRow main) {
		Map<String, List<String>> games = new LinkedHashMap<>();
		TeamMemberRow inMain = null;
		for (TeamMemberRow tm : roster) {
			games.put(Game.valueOf(tm.game()).label(), List.of(tm.position(), tm.tier()));
			if (tm.game().equals(main.game())) {
				inMain = tm;
			}
		}
		return new ClanMember(m.playerId().toString(), m.nickname(), m.role(),
				inMain == null ? "" : inMain.position(), inMain == null ? "" : inMain.tier(),
				inMain == null ? 0 : inMain.matches(), m.joinedAt(), games.isEmpty() ? null : games);
	}

	/** 확정 경기 → ClanMatch (score · ratingDelta 는 이 클랜 기준, 클랜대전 화면 기록과 같은 규칙) */
	private static ClanMatch match(MatchRow m) {
		String score = m.mineIsA() ? m.finalScore() : WarRules.flip(m.finalScore());
		return new ClanMatch(m.id().toString(), m.won() ? "W" : "L", new Opponent(m.oppTag(), m.oppName()),
				"SEASON".equals(m.kind()) ? "시즌 리그" : "매치", Game.valueOf(m.game()).label(), m.startsAt(), score,
				m.delta() == null ? 0 : m.delta());
	}

	/** 리그 — 아직 없으면 "배치 중", 대신 만든 클랜 팀은 null */
	private static String league(TeamRow t) {
		if (MANAGED.equals(t.status())) {
			return null;
		}
		return t.league() == null ? PLACING : t.league();
	}

	/** 게임 팀 1~3개, 게임은 겹치면 안 됨. 게임 · 서버는 코드로 바꿔 둠 */
	private static List<DivisionForm> divisions(List<DivisionForm> divisions) {
		if (divisions == null || divisions.isEmpty()) {
			throw invalid("게임 팀(divisions)을 하나 이상 고르세요");
		}
		var games = new LinkedHashSet<String>();
		var out = new ArrayList<DivisionForm>();
		for (DivisionForm d : divisions) {
			if (d == null) {
				throw invalid("게임 팀(divisions)을 확인해 주세요");
			}
			String game = Game.parse(d.game()).orElseThrow(() -> invalid("게임(divisions.game)을 확인해 주세요")).name();
			String server = strip(d.server());
			if (server == null || !SERVERS.contains(server)) {
				throw invalid("서버(divisions.server)는 KR · ASIA · NA 중 하나입니다");
			}
			if (!games.add(game)) {
				throw invalid("같은 게임 팀을 두 번 만들 수 없습니다");
			}
			out.add(new DivisionForm(game, server));
		}
		return out;
	}

	private static void requirePlayer(AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		if (viewer.role() != User.Role.PLAYER) {
			throw notPlayer();
		}
	}

	private static String orEmpty(String v) {
		return v == null ? "" : v;
	}

	private static String need(String v, int maxLength, String name) {
		String t = max(v, maxLength, name);
		if (t == null) {
			throw invalid(name + " 을 입력해 주세요");
		}
		return t;
	}

	/** 앞뒤 공백 자르고 길이 확인. 비면 null */
	private static String max(String v, int maxLength, String name) {
		String t = strip(v);
		if (t != null && t.length() > maxLength) {
			throw invalid(name + " 는 " + maxLength + "자까지입니다");
		}
		return t;
	}

	private static String strip(String v) {
		if (v == null) {
			return null;
		}
		String t = v.strip();
		return t.isEmpty() ? null : t;
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

	private static ApiException notPlayer() {
		return new ApiException(HttpStatus.FORBIDDEN, "NOT_PLAYER", "선수 계정만 쓸 수 있습니다");
	}

	private static ApiException serverNotFound() {
		return new ApiException(HttpStatus.BAD_REQUEST, "DISCORD_SERVER_NOT_FOUND", "봇이 들어가 있는 디스코드 서버를 찾을 수 없습니다");
	}

	private static ApiException tagTaken() {
		return new ApiException(HttpStatus.CONFLICT, "CLAN_TAG_TAKEN", "이미 쓰고 있는 태그입니다");
	}

	private static ApiException discordTaken() {
		return new ApiException(HttpStatus.CONFLICT, "DISCORD_SERVER_TAKEN", "이미 등록된 디스코드 서버입니다");
	}

	private static ApiException inClanGame() {
		return new ApiException(HttpStatus.CONFLICT, "ALREADY_IN_CLAN_GAME", "이 게임은 이미 다른 클랜 팀에 속해 있습니다");
	}

}
