package com.lftall.inbox;

import static com.lftall.common.Ids.uuid;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.board.BoardApplyService;
import com.lftall.clan.ClanJoinService;
import com.lftall.common.error.ApiException;
import com.lftall.inbox.InboxDtos.Detail;
import com.lftall.inbox.InboxDtos.InboxCount;
import com.lftall.inbox.InboxDtos.InboxItem;
import com.lftall.inbox.InboxRepository.ActionRow;
import com.lftall.inbox.InboxRepository.ItemRow;

/**
 * 신청함 (2026-10-12 결정, #31)
 * - 받은 신청: 나 · 내가 클랜장 · 운영진인 클랜 앞 (상대 구함 · 용병 구함은 그 글 팀의 팀장도). 보낸 신청: 나 · 내가 다루는 팀
 * - 수락 · 거절은 받은 쪽만, 취소는 보낸 쪽만, 대기 중(기한 안)일 때만 (409 REQUEST_NOT_PENDING). 안 보이는 신청은 404
 * - 상대 구함 수락 → 리그 다시 검사 (409 LEAGUE_MISMATCH, 신청은 대기 그대로) → 클랜대전 SCHEDULED + 글 마감 (다른 신청 CLOSED)
 * - 용병 구함 · 용병 지원 수락은 글을 열어 둠, 출전 명단 연결은 나중. 가입 신청은 클랜 관리의 승인 · 거절과 같은 코드
 * - 디스코드: 받은 신청은 대기 · 수락 동안 신청자 것, 보낸 신청은 수락된 뒤 수락한 사람 것 (V12 decided_by_user_id)
 * - 목록을 열면 읽음으로 (응답에는 열기 전 상태). 배지 = 답하지 않은 받은 신청 수
 * - 알림 (#33): 수락 → 신청자에게 수락 알림, 거절 → 신청자에게 마감 알림 (가입 신청은 ClanJoinService 가 보냄)
 */
@Service
public class InboxService {

	private final InboxRepository inbox;
	private final BoardApplyService board;
	private final ClanJoinService joins;
	private final ApplicationEventPublisher events;

	public InboxService(InboxRepository inbox, BoardApplyService board, ClanJoinService joins,
			ApplicationEventPublisher events) {
		this.inbox = inbox;
		this.board = board;
		this.joins = joins;
		this.events = events;
	}

	/** GET /api/inbox */
	@Transactional
	public List<InboxItem> list(AuthSession viewer) {
		UUID me = requireLogin(viewer);
		List<ItemRow> rows = inbox.list(me);
		var received = new ArrayList<UUID>();
		var sent = new ArrayList<UUID>();
		var out = new ArrayList<InboxItem>();
		for (ItemRow r : rows) {
			if (r.unread()) {
				(r.received() ? received : sent).add(r.id());
			}
			out.add(item(r));
		}
		inbox.markRead(received, sent);
		return out;
	}

	/** GET /api/inbox/count */
	@Transactional(readOnly = true)
	public InboxCount count(AuthSession viewer) {
		return new InboxCount(inbox.pendingCount(requireLogin(viewer)));
	}

	/** POST /api/inbox/{id}/accept */
	@Transactional
	public void accept(String id, AuthSession viewer) {
		ActionRow r = received(id, viewer);
		switch (r.kind()) {
			case JOIN -> joins.decide(r.toClanId().toString(), r.id().toString(), viewer, true);
			case MATCH -> {
				inbox.decide(r.id(), RequestStatus.ACCEPTED);
				board.acceptMatch(r.boardPostId(), r.fromTeamId(), r.message(), viewer.userId());
				events.publishEvent(new RequestEvents.Accepted(r.id(), viewer.userId()));
			}
			default -> {
				inbox.decide(r.id(), RequestStatus.ACCEPTED);
				events.publishEvent(new RequestEvents.Accepted(r.id(), viewer.userId()));
			}
		}
		inbox.setDecider(r.id(), viewer.userId());
	}

	/** POST /api/inbox/{id}/decline — 신청한 쪽에는 CLOSED 로 보임 */
	@Transactional
	public void decline(String id, AuthSession viewer) {
		ActionRow r = received(id, viewer);
		if (r.kind() == RequestKind.JOIN) {
			joins.decide(r.toClanId().toString(), r.id().toString(), viewer, false);
		}
		else {
			inbox.decide(r.id(), RequestStatus.DECLINED);
			events.publishEvent(new RequestEvents.Closed(List.of(r.id()), viewer.userId()));
		}
		inbox.setDecider(r.id(), viewer.userId());
	}

	/** DELETE /api/inbox/{id} — 보낸 대기 신청 취소 */
	@Transactional
	public void cancel(String id, AuthSession viewer) {
		ActionRow r = action(id, viewer);
		if (!r.canSend()) {
			throw ApiException.notFound();
		}
		requirePending(r);
		inbox.cancel(r.id());
	}

	// ─────────── 안쪽 ───────────

	private ActionRow received(String id, AuthSession viewer) {
		ActionRow r = action(id, viewer);
		if (!r.canReceive()) {
			throw ApiException.notFound();
		}
		requirePending(r);
		return r;
	}

	private ActionRow action(String id, AuthSession viewer) {
		UUID me = requireLogin(viewer);
		ActionRow r = inbox.lock(uuid(id), me).orElseThrow(ApiException::notFound);
		if (!r.canReceive() && !r.canSend()) {
			throw ApiException.notFound();
		}
		return r;
	}

	private static void requirePending(ActionRow r) {
		if (!r.pending()) {
			throw new ApiException(HttpStatus.CONFLICT, "REQUEST_NOT_PENDING", "이미 처리했거나 마감된 신청입니다");
		}
	}

	private static InboxItem item(ItemRow r) {
		RequestStatus status = r.expired() ? RequestStatus.CLOSED : r.status();
		if (!r.received() && status == RequestStatus.DECLINED) {
			status = RequestStatus.CLOSED;
		}
		String discord;
		if (r.received()) {
			discord = status == RequestStatus.PENDING || status == RequestStatus.ACCEPTED ? r.fromDiscord() : null;
		}
		else {
			discord = status == RequestStatus.ACCEPTED ? r.deciderDiscord() : null;
		}
		Party who = who(r);
		boolean boardKind = r.kind() != RequestKind.JOIN;
		String target = boardKind ? r.postTitle() : r.recruitId() != null ? r.recruitTitle() : r.toClanName();
		Detail detail = boardKind
				? new Detail(r.postGame(), r.postServer(), r.postStartsAt(), r.postFormat(), r.position(), blank(r.tier()),
						r.kind() == RequestKind.MERC ? r.postMinTier() : null, r.league(), r.promo(), r.rosterSize(), null)
				: new Detail(r.joinGame(), r.joinServer(), null, null, blank(r.position()), blank(r.tier()), null, null,
						null, null, r.recruitId() != null ? r.interestGames() : null);
		String msg = r.message() == null || r.message().isBlank() ? null : r.message();
		return new InboxItem(r.id().toString(), r.received() ? "received" : "sent", r.kind().name(), status.name(), r.unread(),
				r.createdAt(), who.name(), who.tag(), who.href(), discord, target, msg,
				r.recruitId() == null ? null : r.recruitId().toString(), detail);
	}

	/** 상대 — 받은 신청은 보낸 팀(상대 구함 · 용병 제안) 또는 보낸 선수, 보낸 신청은 글쓴 클랜 · 선수 또는 가입할 클랜 */
	private static Party who(ItemRow r) {
		if (r.received()) {
			return switch (r.kind()) {
				case MATCH, OFFER -> clan(r.fromClanId(), r.fromClanName(), r.fromClanTag());
				default -> player(r.fromProfileId(), r.fromNickname());
			};
		}
		return switch (r.kind()) {
			case MATCH, MERC -> clan(r.postClanId(), r.postClanName(), r.postClanTag());
			case OFFER -> player(r.authorProfileId(), r.authorNickname());
			default -> clan(r.toClanId(), r.toClanName(), r.toClanTag());
		};
	}

	private record Party(String name, String tag, String href) {
	}

	private static Party clan(UUID id, String name, String tag) {
		return new Party(name == null ? "" : name, tag, id == null ? "" : "/clans/" + id);
	}

	private static Party player(UUID id, String nickname) {
		return new Party(nickname == null ? "" : nickname, null, id == null ? "" : "/players/" + id);
	}

	private static String blank(String v) {
		return v == null || v.isBlank() ? null : v;
	}

	private static UUID requireLogin(AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		return viewer.userId();
	}

}
