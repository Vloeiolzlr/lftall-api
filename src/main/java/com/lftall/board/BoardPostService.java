package com.lftall.board;

import static com.lftall.common.Ids.uuid;
import static com.lftall.common.error.ApiException.invalid;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.board.BoardDtos.Created;
import com.lftall.board.BoardDtos.PostForm;
import com.lftall.board.BoardRepository.PostRow;
import com.lftall.board.BoardRepository.ProfileRow;
import com.lftall.board.BoardRepository.TeamRow;
import com.lftall.common.Codes.Game;
import com.lftall.common.Enums;
import com.lftall.common.error.ApiException;
import com.lftall.inbox.RequestEvents;
import com.lftall.war.WarRules;
import com.lftall.war.WarRules.Rules;

import tools.jackson.databind.json.JsonMapper;

/**
 * 대전 게시판 글쓰기 · 수정 · 마감 (#29)
 * - 상대 구함 · 용병 구함: 그 게임 팀의 클랜장 · 운영진 · 팀장 (403 NOT_CLAN_STAFF). 팀마다 열린 글 3개 (409 BOARD_POST_LIMIT)
 * - 용병 지원: 프로필 주 게임으로만, 포지션 1개, 티어는 프로필에서 (없으면 409 TIER_MISSING). 선수마다 열린 글 1개
 * - 경기 시각: 지금 이후 ~ 작성자 시간대로 14일 뒤 23:59. 수정은 작성자 · 열린 글만, 종류 · 게임은 못 바꿈
 */
@Service
public class BoardPostService {

	private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Seoul");

	private final BoardRepository board;
	private final BoardSupport support;
	private final JsonMapper json;
	private final ApplicationEventPublisher events;

	public BoardPostService(BoardRepository board, BoardSupport support, JsonMapper json,
			ApplicationEventPublisher events) {
		this.board = board;
		this.support = support;
		this.json = json;
		this.events = events;
	}

	/** POST /api/board */
	@Transactional
	public Created create(AuthSession viewer, PostForm f) {
		BoardSupport.requirePlayer(viewer);
		if (f == null) {
			throw invalid("글 내용을 보내 주세요");
		}
		UUID me = viewer.userId();
		String game = Game.parse(f.game()).orElseThrow(() -> invalid("게임(game)을 확인해 주세요")).name();
		BoardKind kind = Enums.of(BoardKind.class, f.kind() == null ? "" : f.kind().strip());
		if (kind == null) {
			throw invalid("글 종류(kind)는 MATCH · MERC_WANTED · MERC_OFFER 중 하나입니다");
		}
		if (kind == BoardKind.MERC_OFFER) {
			ProfileRow p = offerProfile(me, game);
			String server = p.region() == null ? null : BoardSupport.boardServer(p.region());
			Draft d = draft(me, kind, game, null, p, f);
			if (board.openOffers(me) >= BoardRules.OFFER_OPEN_MAX) {
				throw new ApiException(HttpStatus.CONFLICT, "BOARD_POST_LIMIT", "열린 용병 지원 글은 하나까지입니다");
			}
			return new Created(board.insert(kind, game, server, d.league(), me, null, d.title(), d.needs(),
					d.startsAt(), d.format(), d.body(), null, null, d.mercTier()).toString());
		}
		TeamRow team = board.managedTeam(me, game).orElseThrow(BoardSupport::notStaff);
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
		if (f.kind() != null && !f.kind().strip().equals(p.kind().name())) {
			throw invalid("글 종류는 바꿀 수 없습니다");
		}
		if (f.game() != null && !Game.parse(f.game()).map(Game::name).orElse("").equals(p.game())) {
			throw invalid("게임은 바꿀 수 없습니다");
		}
		UUID me = viewer.userId();
		if (p.kind() == BoardKind.MERC_OFFER) {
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

	private Draft draft(UUID me, BoardKind kind, String game, TeamRow team, ProfileRow profile, PostForm f) {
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
		if (format == null && kind != BoardKind.MERC_OFFER) {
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
			case MATCH -> new Draft(title, List.of(), f.startsAt(), format, body,
					rosterJson(f.roster(), BoardRules.MATCH_ROSTER_MIN, positions), null, null, support.boardLeague(team));
			case MERC_WANTED -> {
				if (needs.isEmpty() || needs.size() > BoardRules.NEEDS_MAX) {
					throw invalid("구하는 포지션(needs)은 1~" + BoardRules.NEEDS_MAX + "개입니다");
				}
				String min = f.minTier() == null || f.minTier().isBlank() || "상관없음".equals(f.minTier().strip())
						? null : BoardSupport.limit(f.minTier(), "최소 티어(minTier)");
				yield new Draft(title, needs, f.startsAt(), format, body, rosterJson(f.roster(), 1, positions), min,
						null, support.boardLeague(team));
			}
			default -> {
				if (needs.size() != 1) {
					throw invalid("용병 지원 글은 포지션(needs)을 하나만 고릅니다");
				}
				String tier = support.profileTiers(profile).get(needs.get(0));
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
		BoardSupport.boardServer(p.region());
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
			String pos = BoardSupport.limit(m.get(1), "명단 포지션");
			if (!positions.contains(pos)) {
				throw invalid("포지션은 " + String.join(" · ", positions) + " 중에서 골라 주세요");
			}
			out.add(List.of(BoardSupport.limit(m.get(0), "명단 닉네임"), pos, BoardSupport.limit(m.get(2), "명단 티어")));
		}
		return json.writeValueAsString(out);
	}

	/** 작성자의 열린 글 (남의 글이면 403 NOT_BOARD_AUTHOR) */
	private PostRow authored(String id, AuthSession viewer) {
		BoardSupport.requirePlayer(viewer);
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

	private ZoneId zone(UUID me) {
		try {
			String tz = board.timezone(me);
			return tz == null ? DEFAULT_ZONE : ZoneId.of(tz);
		}
		catch (DateTimeException e) {
			return DEFAULT_ZONE;
		}
	}

}
