package com.lftall.war;

import static com.lftall.common.error.ApiException.invalid;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.clan.ClanDtos.Record;
import com.lftall.clan.TeamStatus;
import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;
import com.lftall.war.WarAccess.Side;
import com.lftall.war.WarDtos.ClanBrief;
import com.lftall.war.WarDtos.ClanWarData;
import com.lftall.war.WarDtos.ClanWarMatch;
import com.lftall.war.WarDtos.LineupForm;
import com.lftall.war.WarDtos.WarHistory;
import com.lftall.war.WarDtos.WarReq;
import com.lftall.war.WarDtos.WarTeam;
import com.lftall.war.WarRepository.ActiveRow;
import com.lftall.war.WarRepository.LineupRow;
import com.lftall.war.WarRepository.RosterRow;
import com.lftall.war.WarRepository.TeamRow;
import com.lftall.war.WarRepository.WarRow;
import com.lftall.war.WarRequestRepository.NoShowRow;
import com.lftall.war.WarRules.Rules;

/**
 * 클랜대전 기본 (2026-10-12 결정, #25)
 * - 게임 팀 단위. 그 클랜 클랜장 · 운영진 또는 그 팀 팀장만 다룸 (클랜원이면 403 NOT_CLAN_STAFF, 남이면 404)
 * - 대전은 서비스 안쪽(create)에서만 만듦 — 대전 게시판 단계에서 연결. PROPOSED 는 받은 팀이 수락 → SCHEDULED,
 *   거절 · 보낸 팀 취소 → CANCELED, 48시간 또는 경기 시각 중 빠른 쪽까지 답이 없으면 WarJob 이 CANCELED
 * - 출전 명단: 팀 명단 닉네임, 포지션마다 앞에 온 사람이 주전, 교체 2명까지. SCHEDULED 이고 경기 전까지만.
 *   주전 평균 티어가 리그보다 2칸 이상 높으면 400 LINEUP_TIER_TOO_HIGH (배치 중이면 검사 안 함)
 * - 결과 · 확정 · 분쟁 판정은 WarResultService, 당사자 확인 · 스크린샷 검사는 WarAccess
 * 일정 변경 · 취소 · 노쇼(#27)는 WarRequestService
 */
@Service
public class WarService {
	private static final int MESSAGE_MAX = 300;

	private final WarRepository wars;
	private final WarRequestRepository requests;
	private final WarAccess access;

	public WarService(WarRepository wars, WarRequestRepository requests, WarAccess access) {
		this.wars = wars;
		this.requests = requests;
		this.access = access;
	}

	// ─────────── 화면 ───────────

	/** GET /api/clan-wars/me — 내가 클랜장 · 운영진(없으면 팀장)인 인증 클랜의 운영 중 팀들. 없으면 404 */
	@Transactional(readOnly = true)
	public ClanWarData me(AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		UUID clanId = wars.myClan(viewer.userId()).orElseThrow(ApiException::notFound);
		List<TeamRow> teams = wars.activeTeams(clanId);
		if (teams.isEmpty()) {
			throw ApiException.notFound();
		}
		var out = new ArrayList<WarTeam>();
		for (TeamRow t : teams) {
			out.add(warTeam(t));
		}
		return new ClanWarData(new ClanBrief(teams.get(0).tag(), teams.get(0).clanName()), out);
	}

	private WarTeam warTeam(TeamRow t) {
		Rules r = WarRules.of(t.game());
		int[] rank = wars.rank(t);
		List<List<String>> roster = wars.roster(t.id()).stream()
			.map(m -> List.of(m.nickname(), m.position(), m.tier()))
			.toList();
		var matches = new ArrayList<ClanWarMatch>();
		for (ActiveRow a : wars.active(t.id())) {
			matches.add(match(t, a));
		}
		var history = wars.history(t.id()).stream().map(h -> {
			String score = h.mineIsA() ? h.finalScore() : WarRules.flip(h.finalScore());
			Integer delta = h.mineIsA() ? h.aDelta() : h.bDelta();
			return new WarHistory(t.id().equals(h.winner()) ? "W" : "L", h.oppTag(), h.oppName(), kind(h.kind()),
					h.startsAt(), score, delta == null ? 0 : delta, h.judged());
		}).toList();
		return new WarTeam(Game.valueOf(t.game()).label(), Game.valueOf(t.game()).logo(), t.server(), r.leagues(), r.tiers(),
				r.need(), r.formats(), r.unit(), r.needNote(), t.rating(), rank[0], rank[1],
				new Record(t.wins(), t.losses()), t.league(), t.placementPlayed(), roster, matches, List.of(), history);
	}

	private ClanWarMatch match(TeamRow t, ActiveRow a) {
		WarRow w = a.war();
		boolean sideA = w.teamA().equals(t.id());
		String ours = sideA ? w.aReport() : w.bReport();
		String theirs = sideA ? w.bReport() : w.aReport();
		String state = switch (w.state()) {
			case PROPOSED -> sideA ? "OUTGOING" : "INCOMING";
			case SCHEDULED -> Instant.now().isBefore(w.startsAt()) ? "SCHEDULED" : "REPORT";
			case REPORTING -> ours != null ? "WAITING" : "CONFIRM";
			default -> w.state().name(); // DISPUTE
		};
		List<LineupRow> lineup = wars.lineup(w.id(), t.id());
		WarReq req = requests.pending(w.id())
			.map(r -> new WarReq(r.type().name(), r.byTeam().equals(t.id()) ? "MINE" : "THEIRS", r.proposedAt(), r.note()))
			.orElse(null);
		NoShowRow ns = w.state() == WarState.DISPUTE ? requests.noShow(w.id()).orElse(null) : null;
		return new ClanWarMatch(w.id().toString(), state, kind(w.kind()), w.promo() ? true : null, a.oppTag(),
				a.oppName(), a.oppRating(), w.startsAt(), w.format(), w.message(), ours, theirs,
				lineup.isEmpty() ? null : ordered(WarRules.of(t.game()), lineup), req, ns == null ? null : true,
				ns == null ? null : ns.reporterTeam().equals(t.id()) ? "MINE" : "THEIRS",
				ns == null ? null : ns.explainUntil(), ns == null ? null : ns.explained());
	}

	// ─────────── 만들기 (서비스 안쪽) ───────────

	/**
	 * 대전 만들기 — 대전 게시판 수락에서 부름 (scheduled = true 면 바로 SCHEDULED, 아니면 PROPOSED).
	 * a = 신청한 팀. 같은 게임 · 서버의 운영 중 팀끼리만, 방식은 그 게임 것만, 경기 시각은 미래만
	 */
	@Transactional
	public UUID create(UUID teamA, UUID teamB, Instant startsAt, String format, String message, boolean promo,
			boolean scheduled, UUID boardPostId) {
		TeamRow a = wars.team(teamA).orElseThrow(ApiException::notFound);
		TeamRow b = wars.team(teamB).orElseThrow(ApiException::notFound);
		if (a.id().equals(b.id()) || a.clanId().equals(b.clanId()) || !a.game().equals(b.game())
				|| !a.server().equals(b.server()) || a.status() != TeamStatus.ACTIVE || b.status() != TeamStatus.ACTIVE) {
			throw invalid("같은 게임 · 서버의 다른 클랜 팀끼리만 대전할 수 있습니다");
		}
		if (!WarRules.of(a.game()).allowsFormat(format)) {
			throw invalid("이 게임에서 고를 수 없는 방식입니다");
		}
		if (startsAt == null || !startsAt.isAfter(Instant.now())) {
			throw invalid("경기 시각은 지금 이후여야 합니다");
		}
		String msg = message == null || message.isBlank() ? null : message.strip();
		if (msg != null && msg.length() > MESSAGE_MAX) {
			throw invalid("메시지는 " + MESSAGE_MAX + "자까지입니다");
		}
		return wars.insert(a.game(), a.server(), a.id(), b.id(), promo, format, startsAt, msg,
				scheduled ? WarState.SCHEDULED : WarState.PROPOSED, boardPostId);
	}

	// ─────────── 받은 · 보낸 신청 ───────────

	/** POST /api/clan-wars/{id}/accept — 받은 팀만 */
	@Transactional
	public void accept(String warId, AuthSession viewer) {
		Side s = access.side(warId, viewer);
		requireIncoming(s);
		wars.setState(s.war().id(), WarState.SCHEDULED);
	}

	/** POST /api/clan-wars/{id}/decline — 받은 팀만 */
	@Transactional
	public void decline(String warId, AuthSession viewer) {
		Side s = access.side(warId, viewer);
		requireIncoming(s);
		wars.setState(s.war().id(), WarState.CANCELED);
	}

	/** DELETE /api/clan-wars/{id} — 보낸 신청 취소 (보낸 팀만, 답하기 전) */
	@Transactional
	public void cancel(String warId, AuthSession viewer) {
		Side s = access.side(warId, viewer);
		if (!s.war().proposalOpen(Instant.now()) || !s.sideA()) {
			throw new ApiException(HttpStatus.CONFLICT, "WAR_NOT_OUTGOING", "답을 기다리는 보낸 신청만 취소할 수 있습니다");
		}
		wars.setState(s.war().id(), WarState.CANCELED);
	}

	private static void requireIncoming(Side s) {
		if (!s.war().proposalOpen(Instant.now()) || s.sideA()) {
			throw new ApiException(HttpStatus.CONFLICT, "WAR_NOT_INCOMING", "답할 수 있는 받은 신청이 아닙니다");
		}
	}

	// ─────────── 출전 명단 ───────────

	/** PUT /api/clan-wars/{id}/lineup — 우리 명단을 통째로 바꿈 */
	@Transactional
	public void saveLineup(String warId, AuthSession viewer, LineupForm form) {
		Side s = access.side(warId, viewer);
		if (s.war().state() != WarState.SCHEDULED || !Instant.now().isBefore(s.war().startsAt())) {
			throw new ApiException(HttpStatus.CONFLICT, "LINEUP_LOCKED", "잡힌 경기의 시작 전에만 명단을 정할 수 있습니다");
		}
		Rules r = WarRules.of(s.team().game());
		List<String> names = form == null || form.members() == null ? List.of() : form.members();
		if (names.size() > WarRules.STARTERS + WarRules.SUBS_MAX) {
			throw lineupInvalid("출전 명단은 주전 5명 + 교체 2명까지입니다");
		}
		Map<String, RosterRow> byName = new HashMap<>();
		for (RosterRow m : wars.roster(s.team().id())) {
			byName.put(m.nickname().toLowerCase(), m);
		}
		var seen = new HashSet<UUID>();
		var filled = new HashMap<String, Integer>();
		var rows = new ArrayList<LineupRow>();
		for (String n : names) {
			RosterRow m = n == null ? null : byName.get(n.trim().toLowerCase());
			if (m == null) {
				throw lineupInvalid("팀 명단에 없는 선수입니다: " + n);
			}
			if (!seen.add(m.userId())) {
				throw lineupInvalid("같은 선수를 두 번 넣었습니다: " + n);
			}
			String slot = r.need().containsKey(WarRules.ANY) ? WarRules.ANY : m.position();
			int have = filled.getOrDefault(slot, 0);
			boolean starter = have < r.need().getOrDefault(slot, 0);
			if (starter) {
				filled.put(slot, have + 1);
			}
			rows.add(new LineupRow(m.userId(), m.nickname(), m.position(), m.tier(), !starter));
		}
		for (var need : r.need().entrySet()) {
			if (filled.getOrDefault(need.getKey(), 0) < need.getValue()) {
				throw lineupInvalid(WarRules.ANY.equals(need.getKey()) ? "주전 5명이 필요합니다"
						: need.getKey() + " 주전 " + need.getValue() + "명이 필요합니다");
			}
		}
		if (rows.stream().filter(LineupRow::sub).count() > WarRules.SUBS_MAX) {
			throw lineupInvalid("교체 선수는 2명까지입니다");
		}
		String league = s.team().league();
		if (league != null) {
			int avg = WarRules.averageTier(r, rows.stream().filter(x -> !x.sub()).map(LineupRow::tier).toList());
			if (avg >= 0 && avg - r.tierIndex(league) >= 2) {
				throw new ApiException(HttpStatus.BAD_REQUEST, "LINEUP_TIER_TOO_HIGH",
						"주전 평균 티어가 " + league + " 리그보다 두 단계 이상 높습니다");
			}
		}
		wars.saveLineup(s.war().id(), s.team().id(), rows);
	}

	// ─────────── 안쪽 ───────────

	/** 명단 응답 순서: 주전 먼저 (need 의 포지션 순서), 그다음 교체 */
	private static List<String> ordered(Rules r, List<LineupRow> rows) {
		var order = new ArrayList<>(r.need().keySet());
		return rows.stream()
			.sorted(Comparator.comparing(LineupRow::sub)
				.thenComparing(x -> {
					int i = order.indexOf(x.position());
					return i < 0 ? order.size() : i;
				})
				.thenComparing(LineupRow::nickname, String.CASE_INSENSITIVE_ORDER))
			.map(LineupRow::nickname)
			.toList();
	}

	private static String kind(WarKind kind) {
		return kind == WarKind.SEASON ? "시즌 리그" : "매치";
	}

	private static ApiException lineupInvalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "LINEUP_INVALID", message);
	}

}
