package com.lftall.board;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.board.BoardDtos.ApplyForm;
import com.lftall.board.BoardDtos.BoardCfg;
import com.lftall.board.BoardDtos.BoardGameData;
import com.lftall.board.BoardDtos.BoardPost;
import com.lftall.board.BoardDtos.BoardViewer;
import com.lftall.board.BoardDtos.Created;
import com.lftall.board.BoardDtos.PostForm;
import com.lftall.board.BoardDtos.ViewerClan;
import com.lftall.board.BoardRepository.PostRow;
import com.lftall.board.BoardRepository.ProfileRow;
import com.lftall.board.BoardRepository.TeamRow;
import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Region;
import com.lftall.common.error.ApiException;
import com.lftall.inbox.RequestEvents;
import com.lftall.war.WarEvents;
import com.lftall.war.WarRules;
import com.lftall.war.WarRules.Rules;
import com.lftall.war.WarService;

import tools.jackson.databind.json.JsonMapper;

/**
 * 대전 게시판 (2026-10-12 결정, #29)
 * - 상대 구함 · 용병 구함: 그 게임 팀의 클랜장 · 운영진 · 팀장 (403 NOT_CLAN_STAFF). 서버 = 팀 서버, 리그 = 팀 리그
 *   (배치 중이면 명단 평균 티어로 정한 임시 리그). 팀마다 열린 글 3개 (409 BOARD_POST_LIMIT)
 * - 용병 지원: 프로필 주 게임으로만, 그 게임 클랜 명단에 있으면 409 ALREADY_IN_CLAN_GAME. 포지션 1개,
 *   티어는 프로필에서 (없으면 409 TIER_MISSING), 리그 = 그 티어. 선수마다 열린 글 1개
 * - 경기 시각: 지금 이후 ~ 작성자 시간대로 14일 뒤 23:59. 수정은 작성자 · 열린 글만, 종류 · 게임은 못 바꿈
 * - 마감 · 경기 시각 지남(BoardJob) → CLOSED, 받은 대기 신청도 CLOSED
 * - 신청: 디스코드 연결 필수 (409 DISCORD_NOT_LINKED), 메시지 500자, 글마다 대기 신청 하나 (409 BOARD_APPLY_PENDING).
 *   상대 구함은 같은 리그끼리만 (409 LEAGUE_MISMATCH), 승강전 조건이면 통과. 기한 48시간 또는 경기 시각
 * - promo: 보는 팀이 리그 1위이고 글쓴 팀이 바로 위 리그 최하위, 두 리그 10팀 이상 (프론트 타입 주석대로 한 방향)
 * 신청 수락은 신청함(#31)에서 부름: 상대 구함 수락 → 리그 다시 검사 → 클랜대전 SCHEDULED + 글 마감. 알림 발송은 알림 단계
 */
@Service
public class BoardService {

	private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Seoul");
	private static final int FIELD_MAX = 30;
	private static final int PROMO_MIN_TEAMS = 10;
	private static final int WAR_MESSAGE_MAX = 300;

	private final BoardRepository board;
	private final WarService wars;
	private final JsonMapper json;
	private final ApplicationEventPublisher events;

	public BoardService(BoardRepository board, WarService wars, JsonMapper json, ApplicationEventPublisher events) {
		this.board = board;
		this.wars = wars;
		this.json = json;
		this.events = events;
	}

	// ─────────── 목록 · 보는 사람 ───────────

	/** GET /api/board?game=&server= — 로그인 안 해도 됨. game · server 를 빼면 전체 */
	@Transactional(readOnly = true)
	public List<BoardPost> list(String game, String server, AuthSession viewer) {
		String g = game == null || game.isBlank() ? null
				: Game.parse(game).orElseThrow(() -> invalid("게임(game)을 확인해 주세요")).name();
		String s = server == null || server.isBlank() ? null : boardServer(server);
		return posts(board.list(g, s), viewer);
	}

	/** GET /api/board/me — 클랜장 · 운영진 · 팀장이면 처음 만든 팀의 클랜, 아니면 프로필 티어 */
	@Transactional(readOnly = true)
	public BoardViewer me(AuthSession viewer) {
		requirePlayer(viewer);
		List<TeamRow> teams = board.managedTeams(viewer.userId());
		String game = teams.isEmpty() ? board.profile(viewer.userId()).map(ProfileRow::game).orElse(null)
				: teams.get(0).game();
		return viewer(viewer.userId(), game);
	}

	/** GET /api/board/games — 클랜 팀이 있는 게임마다 (아니면 프로필 주 게임 하나) 설정 · 글 · 보는 사람 */
	@Transactional(readOnly = true)
	public List<BoardGameData> games(AuthSession viewer) {
		requirePlayer(viewer);
		UUID me = viewer.userId();
		var cfgs = new ArrayList<BoardCfg>();
		for (TeamRow t : board.managedTeams(me)) {
			cfgs.add(new BoardCfg(t.game(), t.server()));
		}
		if (cfgs.isEmpty()) {
			board.profile(me).filter(p -> p.game() != null).ifPresent(p -> cfgs.add(new BoardCfg(p.game(),
					p.region() != null && !"EU".equals(p.region()) ? p.region() : "KR")));
		}
		var out = new ArrayList<BoardGameData>();
		for (BoardCfg c : cfgs) {
			out.add(new BoardGameData(c, posts(board.list(c.game(), c.server()), viewer), viewer(me, c.game())));
		}
		return out;
	}

	private BoardViewer viewer(UUID me, String game) {
		Optional<ProfileRow> profile = board.profile(me);
		String name = profile.map(ProfileRow::nickname).orElse("");
		Map<String, String> tiers = profile.filter(p -> game != null && game.equals(p.game()))
			.map(this::profileTiers)
			.orElse(Map.of());
		ViewerClan clan = game == null ? null : board.managedTeam(me, game).map(t -> {
			int[] rank = board.rank(t);
			return new ViewerClan(t.tag(), t.clanName(), boardLeague(t), rank[0], board.roster(t.id()));
		}).orElse(null);
		String best = "";
		int bestScore = Integer.MIN_VALUE;
		for (String t : tiers.values()) {
			int sc = BoardRules.score(game, t);
			if (sc > bestScore) {
				bestScore = sc;
				best = t;
			}
		}
		return new BoardViewer(name, clan, tiers, best);
	}

	/** 글 목록 → 응답. 보는 팀(그 게임)과 글쓴 팀은 한 번씩만 읽음 */
	private List<BoardPost> posts(List<PostRow> rows, AuthSession viewer) {
		UUID me = viewer == null ? null : viewer.userId();
		Instant now = Instant.now();
		Map<String, Optional<TeamRow>> mine = new HashMap<>();
		Map<UUID, TeamRow> teams = new HashMap<>();
		Map<UUID, int[]> ranks = new HashMap<>();
		var out = new ArrayList<BoardPost>();
		for (PostRow p : rows) {
			Integer rank = null;
			Boolean promo = null;
			if (p.teamId() != null) {
				TeamRow author = teams.computeIfAbsent(p.teamId(), id -> board.team(id).orElse(null));
				if (author != null) {
					rank = ranks.computeIfAbsent(author.id(), id -> board.rank(author))[0];
					if (me != null && "MATCH".equals(p.kind())) {
						TeamRow ours = mine.computeIfAbsent(p.game(), g -> board.managedTeam(me, g)).orElse(null);
						if (ours != null && promo(ours, author, ranks)) {
							promo = true;
						}
					}
				}
			}
			out.add(post(p, now, rank, me != null && me.equals(p.authorUserId()) ? true : null, promo));
		}
		return out;
	}

	private BoardPost post(PostRow p, Instant now, Integer rank, Boolean mine, Boolean promo) {
		boolean clanPost = p.teamId() != null;
		long hours = Math.max(0, Duration.between(now, p.startsAt()).toHours());
		return new BoardPost(p.id().toString(), p.kind(), p.game(), p.server(), p.league(), p.title(), p.startsAt(),
				hours, p.format(), p.positions(), p.body(), clanPost ? p.clanName() : p.nickname(),
				clanPost ? p.clanTag() : "", clanPost ? Objects.requireNonNullElse(rank, 0) : null,
				clanPost ? null : p.warMatches(), roster(p.roster()), p.minTier(), mercTier(p.mercTier()), mine, promo,
				clanPost ? "/clans/" + p.clanId() : p.profileId() == null ? null : "/players/" + p.profileId());
	}

	// ─────────── 글쓰기 · 수정 · 마감 ───────────

	/** POST /api/board */
	@Transactional
	public Created create(AuthSession viewer, PostForm f) {
		requirePlayer(viewer);
		if (f == null) {
			throw invalid("글 내용을 보내 주세요");
		}
		UUID me = viewer.userId();
		String game = Game.parse(f.game()).orElseThrow(() -> invalid("게임(game)을 확인해 주세요")).name();
		String kind = f.kind() == null ? "" : f.kind().strip();
		if (!BoardRules.KINDS.contains(kind)) {
			throw invalid("글 종류(kind)는 MATCH · MERC_WANTED · MERC_OFFER 중 하나입니다");
		}
		if ("MERC_OFFER".equals(kind)) {
			ProfileRow p = offerProfile(me, game);
			String server = p.region() == null ? null : boardServer(p.region());
			Draft d = draft(me, kind, game, null, p, f);
			if (board.openOffers(me) >= BoardRules.OFFER_OPEN_MAX) {
				throw new ApiException(HttpStatus.CONFLICT, "BOARD_POST_LIMIT", "열린 용병 지원 글은 하나까지입니다");
			}
			return new Created(board.insert(kind, game, server, d.league(), me, null, d.title(), d.needs(),
					d.startsAt(), d.format(), d.body(), null, null, d.mercTier()).toString());
		}
		TeamRow team = board.managedTeam(me, game).orElseThrow(BoardService::notStaff);
		Draft d = draft(me, kind, game, team, null, f);
		if (board.openByTeam(team.id()) >= BoardRules.TEAM_OPEN_MAX) {
			throw new ApiException(HttpStatus.CONFLICT, "BOARD_POST_LIMIT",
					"팀마다 열린 글은 " + BoardRules.TEAM_OPEN_MAX + "개까지입니다");
		}
		return new Created(board.insert(kind, game, team.server(), d.league(), me, team.id(), d.title(), d.needs(),
				d.startsAt(), d.format(), d.body(), d.roster(), d.minTier(), null).toString());
	}

	/** PATCH /api/board/{id} — 작성자만, 열린 글만. 종류 · 게임은 못 바꿈 */
	@Transactional
	public void update(String id, AuthSession viewer, PostForm f) {
		PostRow p = authored(id, viewer);
		if (f == null) {
			throw invalid("글 내용을 보내 주세요");
		}
		if (f.kind() != null && !f.kind().strip().equals(p.kind())) {
			throw invalid("글 종류는 바꿀 수 없습니다");
		}
		if (f.game() != null && !Game.parse(f.game()).map(Game::name).orElse("").equals(p.game())) {
			throw invalid("게임은 바꿀 수 없습니다");
		}
		UUID me = viewer.userId();
		if ("MERC_OFFER".equals(p.kind())) {
			Draft d = draft(me, p.kind(), p.game(), null, offerProfile(me, p.game()), f);
			board.update(p.id(), d.league(), d.title(), d.needs(), d.startsAt(), d.format(), d.body(), null, null,
					d.mercTier());
		}
		else {
			TeamRow team = board.team(p.teamId()).orElseThrow(ApiException::notFound);
			Draft d = draft(me, p.kind(), p.game(), team, null, f);
			board.update(p.id(), d.league(), d.title(), d.needs(), d.startsAt(), d.format(), d.body(), d.roster(),
					d.minTier(), null);
		}
		events.publishEvent(new RequestEvents.PostEdited(p.id(), me));
	}

	/** POST /api/board/{id}/close — 작성자만. 받은 대기 신청은 CLOSED (신청자에게 마감 알림) */
	@Transactional
	public void close(String id, AuthSession viewer) {
		events.publishEvent(new RequestEvents.Closed(board.close(authored(id, viewer).id()), viewer.userId()));
	}

	/** 검사를 마친 글 내용 (roster · mercTier 는 JSON) */
	private record Draft(String title, List<String> needs, Instant startsAt, String format, String body,
			String roster, String minTier, String mercTier, String league) {
	}

	private Draft draft(UUID me, String kind, String game, TeamRow team, ProfileRow profile, PostForm f) {
		String title = f.title() == null ? "" : f.title().strip();
		if (title.isEmpty() || title.length() > BoardRules.TITLE_MAX) {
			throw invalid("제목(title)은 1~" + BoardRules.TITLE_MAX + "자입니다");
		}
		String body = f.body() == null ? "" : f.body().strip();
		if (body.length() > BoardRules.BODY_MAX) {
			throw invalid("본문(body)은 " + BoardRules.BODY_MAX + "자까지입니다");
		}
		if (!BoardRules.inRange(f.startsAt(), Instant.now(), zone(me))) {
			throw invalid("경기 시각(startsAt)은 지금부터 " + BoardRules.MAX_DAYS + "일 뒤까지입니다");
		}
		Rules r = WarRules.of(game);
		String format = f.format() == null || f.format().isBlank() ? null : f.format().strip();
		if (format == null && !"MERC_OFFER".equals(kind)) {
			throw invalid("방식(format)을 골라 주세요");
		}
		if (format != null && !r.allowsFormat(format)) {
			throw invalid("이 게임에서 고를 수 없는 방식입니다");
		}
		List<String> positions = BoardRules.positions(game);
		List<String> needs = f.wanted() == null ? List.of() : f.wanted().stream().map(n -> n == null ? "" : n.strip()).toList();
		for (String n : needs) {
			if (!positions.contains(n)) {
				throw invalid("포지션은 " + String.join(" · ", positions) + " 중에서 골라 주세요");
			}
		}
		return switch (kind) {
			case "MATCH" -> new Draft(title, List.of(), f.startsAt(), format, body,
					rosterJson(f.roster(), BoardRules.MATCH_ROSTER_MIN, positions), null, null, boardLeague(team));
			case "MERC_WANTED" -> {
				if (needs.isEmpty() || needs.size() > BoardRules.NEEDS_MAX) {
					throw invalid("구하는 포지션(needs)은 1~" + BoardRules.NEEDS_MAX + "개입니다");
				}
				String min = f.minTier() == null || f.minTier().isBlank() || "상관없음".equals(f.minTier().strip())
						? null : limit(f.minTier(), "최소 티어(minTier)");
				yield new Draft(title, needs, f.startsAt(), format, body, rosterJson(f.roster(), 1, positions), min,
						null, boardLeague(team));
			}
			default -> {
				if (needs.size() != 1) {
					throw invalid("용병 지원 글은 포지션(needs)을 하나만 고릅니다");
				}
				String tier = profileTiers(profile).get(needs.get(0));
				if (tier == null) {
					throw new ApiException(HttpStatus.CONFLICT, "TIER_MISSING", "프로필에 그 포지션 티어를 먼저 적어 주세요");
				}
				yield new Draft(title, needs, f.startsAt(), format, body, null, null,
						json.writeValueAsString(List.of(needs.get(0), tier)), BoardRules.leagueOfTier(game, tier));
			}
		};
	}

	/** 용병 지원 글을 쓸 수 있는 선수 프로필: 주 게임 = 그 게임, 그 게임 클랜 명단에 없음, 지역 = 게시판 서버 */
	private ProfileRow offerProfile(UUID me, String game) {
		ProfileRow p = board.profile(me).orElseThrow(() -> invalid("선수 프로필을 먼저 만들어 주세요"));
		if (!game.equals(p.game())) {
			throw invalid("프로필 주 게임 게시판에만 용병 지원 글을 쓸 수 있습니다");
		}
		if (board.inClanGame(me, game)) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_IN_CLAN_GAME", "이미 그 게임 클랜 명단에 있습니다");
		}
		if (p.region() == null) {
			throw invalid("프로필 지역을 먼저 정해 주세요");
		}
		boardServer(p.region());
		return p;
	}

	/** [닉네임, 포지션, 티어] min ~ 12명 → JSON */
	private String rosterJson(List<List<String>> roster, int min, List<String> positions) {
		List<List<String>> list = roster == null ? List.of() : roster;
		if (list.size() < min || list.size() > BoardRules.ROSTER_MAX) {
			throw invalid("명단(roster)은 " + min + "~" + BoardRules.ROSTER_MAX + "명입니다");
		}
		var out = new ArrayList<List<String>>();
		for (List<String> m : list) {
			if (m == null || m.size() != 3) {
				throw invalid("명단은 [닉네임, 포지션, 티어] 로 보내 주세요");
			}
			String pos = limit(m.get(1), "명단 포지션");
			if (!positions.contains(pos)) {
				throw invalid("포지션은 " + String.join(" · ", positions) + " 중에서 골라 주세요");
			}
			out.add(List.of(limit(m.get(0), "명단 닉네임"), pos, limit(m.get(2), "명단 티어")));
		}
		return json.writeValueAsString(out);
	}

	// ─────────── 신청 ───────────

	/** POST /api/board/{id}/apply */
	@Transactional
	public void apply(String id, AuthSession viewer, ApplyForm f) {
		requirePlayer(viewer);
		UUID me = viewer.userId();
		PostRow p = openPost(id);
		if (me.equals(p.authorUserId())) {
			throw ownPost();
		}
		String message = f == null || f.message() == null ? "" : f.message().strip();
		if (message.length() > BoardRules.MESSAGE_MAX) {
			throw invalid("메시지(message)는 " + BoardRules.MESSAGE_MAX + "자까지입니다");
		}
		if (!board.discordLinked(me)) {
			throw new ApiException(HttpStatus.CONFLICT, "DISCORD_NOT_LINKED", "디스코드를 연결해야 신청할 수 있습니다");
		}
		try {
			switch (p.kind()) {
				case "MATCH" -> applyMatch(p, me, message);
				case "MERC_WANTED" -> applyMerc(p, me, f == null ? null : f.position(), message);
				default -> applyOffer(p, me, message);
			}
		}
		catch (DuplicateKeyException e) {
			throw applyPending();
		}
	}

	private void applyMatch(PostRow p, UUID me, String message) {
		TeamRow ours = applyingTeam(p, me);
		TeamRow author = board.team(p.teamId()).orElseThrow(ApiException::notFound);
		boolean promo = promo(ours, author, new HashMap<>());
		String league = boardLeague(ours);
		if (!promo && !league.equals(p.league())) {
			throw new ApiException(HttpStatus.CONFLICT, "LEAGUE_MISMATCH", "같은 리그 팀끼리만 대전할 수 있습니다");
		}
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("league", league);
		payload.put("promo", promo);
		payload.put("roster", board.roster(ours.id()));
		events.publishEvent(new RequestEvents.Received(
				board.insertRequest("MATCH", p.id(), me, ours.id(), null, p.clanId(), null, message,
				json.writeValueAsString(payload), p.startsAt()), me));
	}

	private void applyMerc(PostRow p, UUID me, String position, String message) {
		String pos = position == null ? "" : position.strip();
		if (!p.positions().contains(pos)) {
			throw invalid("이 글이 구하는 포지션(" + String.join(" · ", p.positions()) + ") 중 하나를 골라 주세요");
		}
		if (board.inClan(p.clanId(), me)) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_CLAN_MEMBER", "이미 이 클랜의 클랜원입니다");
		}
		if (board.inClanGame(me, p.game())) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_IN_CLAN_GAME", "이미 그 게임 클랜 명단에 있습니다");
		}
		requireNoPending(p, me, null);
		String tier = board.profile(me).filter(x -> p.game().equals(x.game())).map(x -> profileTiers(x).get(pos))
			.orElse("");
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("position", pos);
		payload.put("tier", tier == null ? "" : tier);
		events.publishEvent(new RequestEvents.Received(
				board.insertRequest("MERC", p.id(), me, null, null, p.clanId(), pos, message,
				json.writeValueAsString(payload), p.startsAt()), me));
	}

	private void applyOffer(PostRow p, UUID me, String message) {
		TeamRow ours = applyingTeam(p, me);
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("league", boardLeague(ours));
		payload.put("roster", board.roster(ours.id()));
		events.publishEvent(new RequestEvents.Received(
				board.insertRequest("OFFER", p.id(), me, ours.id(), p.authorUserId(), null, null,
				message, json.writeValueAsString(payload), p.startsAt()), me));
	}

	/** 클랜으로 신청하는 글(상대 구함 · 용병 지원): 그 게임 · 서버 팀을 다루는 사람만, 글쓴 클랜이면 안 됨 */
	private TeamRow applyingTeam(PostRow p, UUID me) {
		TeamRow ours = board.managedTeam(me, p.game()).filter(t -> t.server().equals(p.server()))
			.orElseThrow(BoardService::notStaff);
		if (ours.clanId().equals(p.clanId())) {
			throw ownPost();
		}
		requireNoPending(p, me, ours.id());
		return ours;
	}

	private void requireNoPending(PostRow p, UUID me, UUID teamId) {
		if (board.pending(p.id(), me, teamId).isPresent()) {
			throw applyPending();
		}
	}

	/** DELETE /api/board/{id}/apply — 내가(또는 내 팀이) 보낸 대기 신청 취소 */
	@Transactional
	public void cancelApply(String id, AuthSession viewer) {
		requirePlayer(viewer);
		UUID me = viewer.userId();
		PostRow p = board.find(uuid(id)).orElseThrow(ApiException::notFound);
		UUID teamId = board.managedTeam(me, p.game()).map(TeamRow::id).orElse(null);
		var req = board.pending(p.id(), me, teamId)
			.orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "REQUEST_NOT_PENDING", "취소할 대기 신청이 없습니다"));
		board.cancelRequest(req.id());
	}

	/**
	 * 상대 구함 신청 수락 (신청함에서 부름, 신청은 이미 ACCEPTED 로 바꾼 뒤) — 글이 열려 있어야 하고 (409 BOARD_POST_CLOSED),
	 * 지금 리그로 다시 검사 (같은 리그 아니고 승강전도 아니면 409 LEAGUE_MISMATCH → 트랜잭션이 되돌려져 신청은 대기 그대로).
	 * 통과하면 클랜대전 SCHEDULED (a = 신청 팀) 를 만들고 글을 마감 (그 글의 다른 대기 신청은 CLOSED → 마감 알림),
	 * 양쪽에 클랜대전 확정 알림. 만든 경기 id. actor = 수락한 사람
	 */
	@Transactional
	public UUID acceptMatch(UUID postId, UUID fromTeamId, String message, UUID actor) {
		board.lock(postId);
		PostRow p = board.find(postId).orElseThrow(ApiException::notFound);
		if (!"MATCH".equals(p.kind()) || !p.open(Instant.now())) {
			throw new ApiException(HttpStatus.CONFLICT, "BOARD_POST_CLOSED", "마감된 글입니다");
		}
		TeamRow ours = board.team(fromTeamId).orElseThrow(ApiException::notFound);
		TeamRow author = board.team(p.teamId()).orElseThrow(ApiException::notFound);
		boolean promo = promo(ours, author, new HashMap<>());
		String league = author.league() != null ? author.league() : p.league(); // 글쓴 팀이 배치 중이면 글의 리그
		if (!promo && !boardLeague(ours).equals(league)) {
			throw new ApiException(HttpStatus.CONFLICT, "LEAGUE_MISMATCH", "같은 리그 팀끼리만 대전할 수 있습니다");
		}
		String msg = message == null ? null : message.strip();
		if (msg != null && msg.length() > WAR_MESSAGE_MAX) {
			msg = msg.substring(0, WAR_MESSAGE_MAX);
		}
		UUID warId = wars.create(ours.id(), author.id(), p.startsAt(), p.format(), msg, promo, true, p.id());
		events.publishEvent(new RequestEvents.Closed(board.close(p.id()), actor));
		events.publishEvent(new WarEvents.Scheduled(warId, actor));
		return warId;
	}

	// ─────────── 리그 · 승강전 ───────────

	/** 게시판 리그 — 배치 중이면 명단 평균 티어 (없으면 가장 아래 리그) */
	private String boardLeague(TeamRow t) {
		if (t.league() != null) {
			return t.league();
		}
		Rules r = WarRules.of(t.game());
		int idx = WarRules.averageTier(r, board.roster(t.id()).stream().map(m -> BoardRules.tierName(m.get(2))).toList());
		return r.tiers().get(Math.max(idx, 0));
	}

	/** 승강전 조건: ours 가 리그 1위, author 가 바로 위 리그 최하위, 두 리그 모두 배치 끝난 팀 10팀 이상 */
	private boolean promo(TeamRow ours, TeamRow author, Map<UUID, int[]> ranks) {
		if (ours.league() == null || author.league() == null || ours.clanId().equals(author.clanId())
				|| !ours.game().equals(author.game()) || !ours.server().equals(author.server())
				|| !author.league().equals(BoardRules.leagueAbove(ours.game(), ours.league()))) {
			return false;
		}
		int[] r1 = ranks.computeIfAbsent(ours.id(), id -> board.rank(ours));
		int[] r2 = ranks.computeIfAbsent(author.id(), id -> board.rank(author));
		return r1[0] == 1 && r1[1] >= PROMO_MIN_TEAMS && r2[0] == r2[1] && r2[1] >= PROMO_MIN_TEAMS;
	}

	// ─────────── 안쪽 ───────────

	/** 프로필의 포지션별 티어 — 주 포지션은 current_tier + 단계, 나머지는 sub_tiers */
	private Map<String, String> profileTiers(ProfileRow p) {
		var out = new LinkedHashMap<String, String>();
		if (p == null) {
			return out;
		}
		if (p.position() != null && !p.position().isBlank() && p.tier() != null && !p.tier().isBlank()) {
			out.put(p.position().strip(), withDivision(p.tier(), p.division()));
		}
		if (p.subTiers() != null) {
			for (SubTier s : json.readValue(p.subTiers(), SubTier[].class)) {
				if (s.position() != null && !s.position().isBlank() && s.tier() != null && !s.tier().isBlank()) {
					out.putIfAbsent(s.position().strip(), withDivision(s.tier(), s.division()));
				}
			}
		}
		return out;
	}

	private record SubTier(String position, String tier, String division) {
	}

	private static String withDivision(String tier, String division) {
		return division == null || division.isBlank() ? tier.strip() : tier.strip() + " " + division.strip();
	}

	/** 열린 글을 잠그고 읽음 (마감 · 경기 시각 지남이면 409) */
	private PostRow openPost(String id) {
		UUID postId = uuid(id);
		board.lock(postId);
		PostRow p = board.find(postId).orElseThrow(ApiException::notFound);
		if (!p.open(Instant.now())) {
			throw new ApiException(HttpStatus.CONFLICT, "BOARD_POST_CLOSED", "마감된 글입니다");
		}
		return p;
	}

	/** 작성자의 열린 글 (남의 글이면 403 NOT_BOARD_AUTHOR) */
	private PostRow authored(String id, AuthSession viewer) {
		requirePlayer(viewer);
		UUID postId = uuid(id);
		board.lock(postId);
		PostRow p = board.find(postId).orElseThrow(ApiException::notFound);
		if (!viewer.userId().equals(p.authorUserId())) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_BOARD_AUTHOR", "글쓴이만 할 수 있습니다");
		}
		if (!p.open(Instant.now())) {
			throw new ApiException(HttpStatus.CONFLICT, "BOARD_POST_CLOSED", "마감된 글입니다");
		}
		return p;
	}

	private List<List<String>> roster(String rosterJson) {
		if (rosterJson == null) {
			return null;
		}
		var out = new ArrayList<List<String>>();
		for (String[] m : json.readValue(rosterJson, String[][].class)) {
			out.add(List.of(m));
		}
		return out;
	}

	private List<String> mercTier(String mercJson) {
		return mercJson == null ? null : List.of(json.readValue(mercJson, String[].class));
	}

	private ZoneId zone(UUID me) {
		try {
			String tz = board.timezone(me);
			return tz == null ? DEFAULT_ZONE : ZoneId.of(tz);
		}
		catch (DateTimeException e) {
			return DEFAULT_ZONE;
		}
	}

	/** 게시판 서버는 KR · ASIA · NA */
	private static String boardServer(String value) {
		return Region.parse(value)
			.filter(r -> r != Region.EU)
			.map(Region::name)
			.orElseThrow(() -> invalid("서버(server)는 KR · ASIA · NA 중 하나입니다"));
	}

	private static void requirePlayer(AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		if (viewer.role() != User.Role.PLAYER) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_PLAYER", "선수 계정만 쓸 수 있습니다");
		}
	}

	private static String limit(String v, String label) {
		String s = v == null ? "" : v.strip();
		if (s.isEmpty() || s.length() > FIELD_MAX) {
			throw invalid(label + "은(는) 1~" + FIELD_MAX + "자입니다");
		}
		return s;
	}

	private static ApiException notStaff() {
		return new ApiException(HttpStatus.FORBIDDEN, "NOT_CLAN_STAFF", "그 게임 팀의 클랜장 · 운영진 · 팀장만 할 수 있습니다");
	}

	private static ApiException ownPost() {
		return new ApiException(HttpStatus.CONFLICT, "OWN_BOARD_POST", "우리 글에는 신청할 수 없습니다");
	}

	private static ApiException applyPending() {
		return new ApiException(HttpStatus.CONFLICT, "BOARD_APPLY_PENDING", "이미 신청해 둔 글입니다");
	}

	private static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
