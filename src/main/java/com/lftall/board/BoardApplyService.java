package com.lftall.board;

import static com.lftall.common.Ids.uuid;
import static com.lftall.common.error.ApiException.invalid;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.board.BoardDtos.ApplyForm;
import com.lftall.board.BoardRepository.PostRow;
import com.lftall.board.BoardRepository.TeamRow;
import com.lftall.common.error.ApiException;
import com.lftall.inbox.RequestEvents;
import com.lftall.inbox.RequestKind;
import com.lftall.war.WarEvents;
import com.lftall.war.WarRules;
import com.lftall.war.WarService;

import tools.jackson.databind.json.JsonMapper;

/**
 * 대전 게시판 신청 (#29) — 디스코드 연결 필수 (409 DISCORD_NOT_LINKED), 메시지 500자, 글마다 대기 신청 하나 (409 BOARD_APPLY_PENDING).
 * 상대 구함은 같은 리그끼리만 (409 LEAGUE_MISMATCH), 승강전 조건이면 통과. 용병 지원은 그 게임 클랜 명단에 있으면 409 ALREADY_IN_CLAN_GAME.
 * 신청 수락은 신청함(#31)에서 부름: 상대 구함 수락 → 리그 다시 검사 → 클랜대전 SCHEDULED + 글 마감
 */
@Service
public class BoardApplyService {

	private static final int WAR_MESSAGE_MAX = 300;

	private final BoardRepository board;
	private final BoardSupport support;
	private final WarService wars;
	private final JsonMapper json;
	private final ApplicationEventPublisher events;

	public BoardApplyService(BoardRepository board, BoardSupport support, WarService wars, JsonMapper json,
			ApplicationEventPublisher events) {
		this.board = board;
		this.support = support;
		this.wars = wars;
		this.json = json;
		this.events = events;
	}

	/** POST /api/board/{id}/apply */
	@Transactional
	public void apply(String id, AuthSession viewer, ApplyForm f) {
		BoardSupport.requirePlayer(viewer);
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
				case MATCH -> applyMatch(p, me, message);
				case MERC_WANTED -> applyMerc(p, me, f == null ? null : f.position(), message);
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
		boolean promo = support.promo(ours, author, new HashMap<>());
		String league = support.boardLeague(ours);
		if (!promo && !league.equals(p.league())) {
			throw new ApiException(HttpStatus.CONFLICT, "LEAGUE_MISMATCH", "같은 리그 팀끼리만 대전할 수 있습니다");
		}
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("league", league);
		payload.put("promo", promo);
		payload.put("roster", board.roster(ours.id()));
		events.publishEvent(new RequestEvents.Received(
				board.insertRequest(RequestKind.MATCH, p.id(), me, ours.id(), null, p.clanId(), null, message,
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
		String tier = board.profile(me).filter(x -> p.game().equals(x.game())).map(x -> support.profileTiers(x).get(pos))
			.orElse("");
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("position", pos);
		payload.put("tier", tier == null ? "" : tier);
		events.publishEvent(new RequestEvents.Received(
				board.insertRequest(RequestKind.MERC, p.id(), me, null, null, p.clanId(), pos, message,
				json.writeValueAsString(payload), p.startsAt()), me));
	}

	private void applyOffer(PostRow p, UUID me, String message) {
		TeamRow ours = applyingTeam(p, me);
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("league", support.boardLeague(ours));
		payload.put("roster", board.roster(ours.id()));
		events.publishEvent(new RequestEvents.Received(
				board.insertRequest(RequestKind.OFFER, p.id(), me, ours.id(), p.authorUserId(), null, null,
				message, json.writeValueAsString(payload), p.startsAt()), me));
	}

	/** 클랜으로 신청하는 글(상대 구함 · 용병 지원): 그 게임 · 서버 팀을 다루는 사람만, 글쓴 클랜이면 안 됨 */
	private TeamRow applyingTeam(PostRow p, UUID me) {
		TeamRow ours = board.managedTeam(me, p.game()).filter(t -> t.server().equals(p.server()))
			.orElseThrow(BoardSupport::notStaff);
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
		BoardSupport.requirePlayer(viewer);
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
		if (p.kind() != BoardKind.MATCH || !p.open(Instant.now())) {
			throw new ApiException(HttpStatus.CONFLICT, "BOARD_POST_CLOSED", "마감된 글입니다");
		}
		TeamRow ours = board.team(fromTeamId).orElseThrow(ApiException::notFound);
		TeamRow author = board.team(p.teamId()).orElseThrow(ApiException::notFound);
		boolean promo = support.promo(ours, author, new HashMap<>());
		String league = author.league() != null ? author.league() : p.league(); // 글쓴 팀이 배치 중이면 글의 리그
		if (!promo && !support.boardLeague(ours).equals(league)) {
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

	private static ApiException ownPost() {
		return new ApiException(HttpStatus.CONFLICT, "OWN_BOARD_POST", "우리 글에는 신청할 수 없습니다");
	}

	private static ApiException applyPending() {
		return new ApiException(HttpStatus.CONFLICT, "BOARD_APPLY_PENDING", "이미 신청해 둔 글입니다");
	}

}
