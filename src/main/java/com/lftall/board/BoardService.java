package com.lftall.board;

import static com.lftall.common.error.ApiException.invalid;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.board.BoardDtos.BoardCfg;
import com.lftall.board.BoardDtos.BoardGameData;
import com.lftall.board.BoardDtos.BoardPost;
import com.lftall.board.BoardDtos.BoardViewer;
import com.lftall.board.BoardDtos.ViewerClan;
import com.lftall.board.BoardRepository.PostRow;
import com.lftall.board.BoardRepository.ProfileRow;
import com.lftall.board.BoardRepository.TeamRow;
import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;
import com.lftall.war.WarRules;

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
 * 글쓰기 · 수정 · 마감은 BoardPostService, 신청 · 신청 수락은 BoardApplyService. 신청 수락은 신청함(#31)에서 부름: 상대 구함 수락 → 리그 다시 검사 → 클랜대전 SCHEDULED + 글 마감. 알림 발송은 알림 단계
 */
@Service
public class BoardService {

	private final BoardRepository board;
	private final BoardSupport support;
	private final JsonMapper json;

	public BoardService(BoardRepository board, BoardSupport support, JsonMapper json) {
		this.board = board;
		this.support = support;
		this.json = json;
	}

	/** GET /api/board?game=&server= — 로그인 안 해도 됨. game · server 를 빼면 전체 */
	@Transactional(readOnly = true)
	public List<BoardPost> list(String game, String server, AuthSession viewer) {
		String g = game == null || game.isBlank() ? null
				: Game.parse(game).orElseThrow(() -> invalid("게임(game)을 확인해 주세요")).name();
		String s = server == null || server.isBlank() ? null : BoardSupport.boardServer(server);
		return posts(board.list(g, s), viewer);
	}

	/** GET /api/board/me — 클랜장 · 운영진 · 팀장이면 처음 만든 팀의 클랜, 아니면 프로필 티어 */
	@Transactional(readOnly = true)
	public BoardViewer me(AuthSession viewer) {
		BoardSupport.requirePlayer(viewer);
		List<TeamRow> teams = board.managedTeams(viewer.userId());
		String game = teams.isEmpty() ? board.profile(viewer.userId()).map(ProfileRow::game).orElse(null)
				: teams.get(0).game();
		return viewer(viewer.userId(), game);
	}

	/** GET /api/board/games — 클랜 팀이 있는 게임마다 (아니면 프로필 주 게임 하나) 설정 · 글 · 보는 사람 */
	@Transactional(readOnly = true)
	public List<BoardGameData> games(AuthSession viewer) {
		BoardSupport.requirePlayer(viewer);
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
			.map(support::profileTiers)
			.orElse(Map.of());
		ViewerClan clan = game == null ? null : board.managedTeam(me, game).map(t -> {
			int[] rank = board.rank(t);
			return new ViewerClan(t.tag(), t.clanName(), support.boardLeague(t), rank[0], board.roster(t.id()));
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
					if (me != null && p.kind() == BoardKind.MATCH) {
						TeamRow ours = mine.computeIfAbsent(p.game(), g -> board.managedTeam(me, g)).orElse(null);
						if (ours != null && support.promo(ours, author, ranks)) {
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
		return new BoardPost(p.id().toString(), p.kind().name(), p.game(), p.server(), p.league(), p.title(), p.startsAt(),
				hours, p.format(), p.positions(), p.body(), clanPost ? p.clanName() : p.nickname(),
				clanPost ? p.clanTag() : "", clanPost ? Objects.requireNonNullElse(rank, 0) : null,
				clanPost ? null : p.warMatches(), roster(p.roster()), p.minTier(), mercTier(p.mercTier()), mine, promo,
				clanPost ? "/clans/" + p.clanId() : p.profileId() == null ? null : "/players/" + p.profileId());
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

}
