package com.lftall.war;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.clan.ClanDtos.Record;
import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;
import com.lftall.upload.FileStorage;
import com.lftall.war.WarDtos.ClanBrief;
import com.lftall.war.WarDtos.ClanWarData;
import com.lftall.war.WarDtos.ClanWarMatch;
import com.lftall.war.WarDtos.LineupForm;
import com.lftall.war.WarDtos.ReportForm;
import com.lftall.war.WarDtos.WarHistory;
import com.lftall.war.WarDtos.WarReq;
import com.lftall.war.WarDtos.WarTeam;
import com.lftall.war.WarRepository.ActiveRow;
import com.lftall.war.WarRepository.LineupRow;
import com.lftall.war.WarRepository.RosterRow;
import com.lftall.war.WarRepository.TeamRow;
import com.lftall.war.WarRequestRepository.NoShowRow;
import com.lftall.war.WarRepository.WarRow;
import com.lftall.war.WarRules.Rules;

/**
 * 클랜대전 기본 (2026-10-12 결정, #25)
 * - 게임 팀 단위. 그 클랜 클랜장 · 운영진 또는 그 팀 팀장만 다룸 (클랜원이면 403 NOT_CLAN_STAFF, 남이면 404)
 * - 대전은 서비스 안쪽(create)에서만 만듦 — 대전 게시판 단계에서 연결. PROPOSED 는 받은 팀이 수락 → SCHEDULED,
 *   거절 · 보낸 팀 취소 → CANCELED, 48시간 또는 경기 시각 중 빠른 쪽까지 답이 없으면 WarJob 이 CANCELED
 * - 출전 명단: 팀 명단 닉네임, 포지션마다 앞에 온 사람이 주전, 교체 2명까지. SCHEDULED 이고 경기 전까지만.
 *   주전 평균 티어가 리그보다 2칸 이상 높으면 400 LINEUP_TIER_TOO_HIGH (배치 중이면 검사 안 함)
 * - 결과: 경기 시각이 지나야 (409 WAR_NOT_STARTED). 상대가 넣기 전엔 고칠 수 있음. 같으면 확정, 다르면 DISPUTE,
 *   한쪽만이면 처음 입력 + 48시간 뒤 그 결과로 확정 (WarJob)
 * - 확정: Elo K=32 (승강전 48), 배치 5경기가 끝나면 주전 평균 티어로 리그 배정, 승강전에서 아래 리그가 이기면 리그 맞바꿈
 * 일정 변경 · 취소 · 노쇼(#27)는 WarRequestService, 운영팀 분쟁 판정(#43)은 judge (admin.DisputeReviewService 가 부름)
 * 알림 (#33): 상대가 결과를 먼저 넣음 → 우리 팀, 확정 · 분쟁 → 양쪽 (확정 알림은 게시판 수락에서)
 */
@Service
public class WarService {

	private static final int SCREENSHOTS_MAX = 5;
	private static final int MESSAGE_MAX = 300;

	private final WarRepository wars;
	private final WarRequestRepository requests;
	private final FileStorage storage;
	private final ApplicationEventPublisher events;

	public WarService(WarRepository wars, WarRequestRepository requests, FileStorage storage,
			ApplicationEventPublisher events) {
		this.wars = wars;
		this.requests = requests;
		this.storage = storage;
		this.events = events;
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
		return new WarTeam(Game.valueOf(t.game()).label(), logo(t.game()), t.server(), r.leagues(), r.tiers(),
				r.need(), r.formats(), r.unit(), r.needNote(), t.rating(), rank[0], rank[1],
				new Record(t.wins(), t.losses()), t.league(), t.placementPlayed(), roster, matches, List.of(), history);
	}

	private ClanWarMatch match(TeamRow t, ActiveRow a) {
		WarRow w = a.war();
		boolean sideA = w.teamA().equals(t.id());
		String ours = sideA ? w.aReport() : w.bReport();
		String theirs = sideA ? w.bReport() : w.aReport();
		String state = switch (w.state()) {
			case "PROPOSED" -> sideA ? "OUTGOING" : "INCOMING";
			case "SCHEDULED" -> Instant.now().isBefore(w.startsAt()) ? "SCHEDULED" : "REPORT";
			case "REPORTING" -> ours != null ? "WAITING" : "CONFIRM";
			default -> w.state(); // DISPUTE
		};
		List<LineupRow> lineup = wars.lineup(w.id(), t.id());
		WarReq req = requests.pending(w.id())
			.map(r -> new WarReq(r.type(), r.byTeam().equals(t.id()) ? "MINE" : "THEIRS", r.proposedAt(), r.note()))
			.orElse(null);
		NoShowRow ns = "DISPUTE".equals(w.state()) ? requests.noShow(w.id()).orElse(null) : null;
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
				|| !a.server().equals(b.server()) || !"ACTIVE".equals(a.status()) || !"ACTIVE".equals(b.status())) {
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
				scheduled ? "SCHEDULED" : "PROPOSED", boardPostId);
	}

	// ─────────── 받은 · 보낸 신청 ───────────

	/** POST /api/clan-wars/{id}/accept — 받은 팀만 */
	@Transactional
	public void accept(String warId, AuthSession viewer) {
		Side s = side(warId, viewer);
		requireIncoming(s);
		wars.setState(s.war().id(), "SCHEDULED");
	}

	/** POST /api/clan-wars/{id}/decline — 받은 팀만 */
	@Transactional
	public void decline(String warId, AuthSession viewer) {
		Side s = side(warId, viewer);
		requireIncoming(s);
		wars.setState(s.war().id(), "CANCELED");
	}

	/** DELETE /api/clan-wars/{id} — 보낸 신청 취소 (보낸 팀만, 답하기 전) */
	@Transactional
	public void cancel(String warId, AuthSession viewer) {
		Side s = side(warId, viewer);
		if (!s.war().proposalOpen(Instant.now()) || !s.sideA()) {
			throw new ApiException(HttpStatus.CONFLICT, "WAR_NOT_OUTGOING", "답을 기다리는 보낸 신청만 취소할 수 있습니다");
		}
		wars.setState(s.war().id(), "CANCELED");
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
		Side s = side(warId, viewer);
		if (!"SCHEDULED".equals(s.war().state()) || !Instant.now().isBefore(s.war().startsAt())) {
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

	// ─────────── 결과 ───────────

	/** POST /api/clan-wars/{id}/report — 우리 기준 스코어 */
	@Transactional
	public void report(String warId, AuthSession viewer, ReportForm form) {
		Side s = side(warId, viewer);
		WarRow w = s.war();
		// REPORTING = 한쪽만 입력한 상태 → 내가 먼저 넣었으면 고치기, 상대가 먼저 넣었으면 확인
		if (!"SCHEDULED".equals(w.state()) && !"REPORTING".equals(w.state())) {
			throw new ApiException(HttpStatus.CONFLICT, "WAR_NOT_REPORTABLE", "결과를 입력할 수 있는 경기가 아닙니다");
		}
		if (Instant.now().isBefore(w.startsAt())) {
			throw new ApiException(HttpStatus.CONFLICT, "WAR_NOT_STARTED", "경기 시각이 지나야 결과를 입력할 수 있습니다");
		}
		String score = WarRules.normalizeScore(w.format(), form == null ? null : form.score());
		if (score == null) {
			throw invalid(w.format() + " 에서 고를 수 있는 스코어가 아닙니다");
		}
		List<String> shots = screenshots(viewer, form.screenshots());
		wars.report(w.id(), s.sideA(), score);
		if (!shots.isEmpty()) {
			wars.insertEvidence(w.id(), s.team().id(), "REPORT", null, shots);
		}
		String theirs = s.sideA() ? w.bReport() : w.aReport();
		String mine = s.sideA() ? w.aReport() : w.bReport();
		if (theirs == null) {
			if (mine == null) { // 처음 넣을 때만 상대에게 알림 (고칠 때는 안 보냄)
				events.publishEvent(new WarEvents.Reported(w.id(), s.team().id(), viewer.userId()));
			}
			return; // 상대 입력 대기 (48시간 뒤 자동 확정)
		}
		if (WarRules.flip(theirs).equals(score)) {
			finish(w, s.sideA() ? score : WarRules.flip(score));
			events.publishEvent(new WarEvents.Confirmed(w.id(), viewer.userId(), false));
		}
		else {
			wars.dispute(w.id());
			events.publishEvent(new WarEvents.Disputed(w.id(), viewer.userId()));
		}
	}

	/** WarJob: 한쪽만 입력하고 48시간이 지난 대전 → 그 결과로 확정 */
	@Transactional
	public boolean autoConfirm(UUID warId) {
		WarRow w = wars.lock(warId).orElse(null);
		if (w == null || !"REPORTING".equals(w.state()) || w.autoConfirmAt() == null
				|| w.autoConfirmAt().isAfter(Instant.now())) {
			return false;
		}
		finish(w, w.aReport() != null ? w.aReport() : WarRules.flip(w.bReport()));
		events.publishEvent(new WarEvents.Confirmed(w.id(), null, false));
		return true;
	}

	/**
	 * 운영팀 분쟁 판정 (6-4) — 분쟁 중인 경기를 scoreA(a 기준)로 확정. countPlayers = 결과 불일치면 true,
	 * 노쇼 몰수면 false. 호출하는 쪽이 경기를 이미 잠금 (같은 트랜잭션)
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void judge(UUID warId, String scoreA, boolean countPlayers) {
		WarRow w = wars.lock(warId).orElseThrow(ApiException::notFound);
		finish(w, scoreA, countPlayers);
	}

	private void finish(WarRow w, String scoreA) {
		finish(w, scoreA, true);
	}

	/**
	 * 확정 — scoreA 는 a 기준. 레이팅 · 승패 · 배치 · 승강전, countPlayers 면 출전 선수 경기 수 +1
	 * (노쇼 몰수승은 경기를 안 했으니 false)
	 */
	void finish(WarRow w, String scoreA, boolean countPlayers) {
		wars.lockTeams(w.teamA(), w.teamB());
		TeamRow a = wars.team(w.teamA()).orElseThrow();
		TeamRow b = wars.team(w.teamB()).orElseThrow();
		boolean aWon = WarRules.wins(scoreA);
		int aDelta = WarRules.delta(a.rating(), b.rating(), aWon, w.promo());
		int bDelta = WarRules.delta(b.rating(), a.rating(), !aWon, w.promo());
		wars.confirm(w.id(), scoreA, aWon ? a.id() : b.id(), aDelta, bDelta);
		if (countPlayers) {
			wars.countMatches(w.id());
		}
		int aPlayed = wars.applyResult(a.id(), aDelta, aWon);
		int bPlayed = wars.applyResult(b.id(), bDelta, !aWon);
		place(a, aPlayed, w.id());
		place(b, bPlayed, w.id());
		if (w.promo() && a.league() != null && b.league() != null) {
			TeamRow winner = aWon ? a : b;
			TeamRow loser = aWon ? b : a;
			Rules r = WarRules.of(a.game());
			if (r.tierIndex(winner.league()) < r.tierIndex(loser.league())) {
				wars.changeLeague(winner.id(), winner.league(), loser.league(), "PROMOTION", w.id());
				wars.changeLeague(loser.id(), loser.league(), winner.league(), "RELEGATION", w.id());
			}
		}
	}

	/** 배치 5경기가 막 끝났으면 그 경기들 주전 평균 티어 → 리그 (명단이 없으면 팀 명단 평균, 그것도 없으면 맨 아래) */
	private void place(TeamRow t, int played, UUID warId) {
		if (t.league() != null || played < WarRules.PLACEMENT_GAMES) {
			return;
		}
		Rules r = WarRules.of(t.game());
		int idx = WarRules.averageTier(r, wars.placementTiers(t.id()));
		if (idx < 0) {
			idx = WarRules.averageTier(r, wars.rosterTiers(t.id()));
		}
		wars.changeLeague(t.id(), null, r.tiers().get(Math.max(idx, 0)), "PLACEMENT", warId);
	}

	// ─────────── 안쪽 ───────────

	/** 보는 사람 쪽 팀 */
	record Side(WarRow war, TeamRow team, boolean sideA) {

		UUID otherTeam() {
			return sideA ? war.teamB() : war.teamA();
		}
	}

	/** 대전을 잠그고 보는 사람이 다룰 수 있는 쪽을 찾음. 클랜원이지만 권한 없으면 403, 남이면 404 */
	Side side(String warId, AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		WarRow w = wars.lock(uuid(warId)).orElseThrow(ApiException::notFound);
		for (UUID teamId : List.of(w.teamA(), w.teamB())) {
			if (wars.canManage(teamId, viewer.userId())) {
				return new Side(w, wars.team(teamId).orElseThrow(), teamId.equals(w.teamA()));
			}
		}
		if (wars.inClanOf(w.teamA(), viewer.userId()) || wars.inClanOf(w.teamB(), viewer.userId())) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_CLAN_STAFF", "클랜장 · 운영진 · 팀장만 할 수 있습니다");
		}
		throw ApiException.notFound();
	}

	/** 결과 · 노쇼 · 소명 스크린샷: 내가 WAR_SHOT 으로 올린 공개 파일만 5장까지 */
	List<String> screenshots(AuthSession viewer, List<String> urls) {
		if (urls == null || urls.isEmpty()) {
			return List.of();
		}
		if (urls.size() > SCREENSHOTS_MAX) {
			throw invalid("스크린샷은 " + SCREENSHOTS_MAX + "장까지입니다");
		}
		String prefix = storage.publicUrl("");
		for (String u : urls) {
			if (u == null || !u.startsWith(prefix) || !wars.ownsUpload(viewer.userId(), u.substring(prefix.length()))) {
				throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD", "직접 올린 결과 스크린샷만 쓸 수 있습니다");
			}
		}
		return List.copyOf(urls);
	}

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

	private static String kind(String kind) {
		return "SEASON".equals(kind) ? "시즌 리그" : "매치";
	}

	/** 게임 로고 — 프론트 public/games 의 파일 (클랜 화면과 같은 경로) */
	private static String logo(String game) {
		return switch (Game.valueOf(game)) {
			case OW2 -> "/games/ow2.png";
			case VAL -> "/games/valorant.svg";
			case LOL -> "/games/lol.png";
		};
	}

	private static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
	}

	private static ApiException lineupInvalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "LINEUP_INVALID", message);
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
