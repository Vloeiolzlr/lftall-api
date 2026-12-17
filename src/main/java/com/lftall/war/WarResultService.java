package com.lftall.war;

import static com.lftall.common.error.ApiException.invalid;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.error.ApiException;
import com.lftall.war.WarAccess.Side;
import com.lftall.war.WarDtos.ReportForm;
import com.lftall.war.WarRepository.TeamRow;
import com.lftall.war.WarRepository.WarRow;
import com.lftall.war.WarRules.Rules;

/**
 * 클랜대전 결과 (#25)
 * - 결과: 경기 시각이 지나야 (409 WAR_NOT_STARTED). 상대가 넣기 전엔 고칠 수 있음. 같으면 확정, 다르면 DISPUTE,
 *   한쪽만이면 처음 입력 + 48시간 뒤 그 결과로 확정 (WarJob)
 * - 확정: Elo K=32 (승강전 48), 배치 5경기가 끝나면 주전 평균 티어로 리그 배정, 승강전에서 아래 리그가 이기면 리그 맞바꿈
 * - 운영팀 분쟁 판정(#43)은 judge (admin.DisputeReviewService 가 부름), 노쇼 몰수승은 WarRequestService 가 finish
 * 알림 (#33): 상대가 결과를 먼저 넣음 → 우리 팀, 확정 · 분쟁 → 양쪽
 */
@Service
public class WarResultService {

	private final WarRepository wars;
	private final WarAccess access;
	private final ApplicationEventPublisher events;

	public WarResultService(WarRepository wars, WarAccess access, ApplicationEventPublisher events) {
		this.wars = wars;
		this.access = access;
		this.events = events;
	}

	/** POST /api/clan-wars/{id}/report — 우리 기준 스코어 */
	@Transactional
	public void report(String warId, AuthSession viewer, ReportForm form) {
		Side s = access.side(warId, viewer);
		WarRow w = s.war();
		// REPORTING = 한쪽만 입력한 상태 → 내가 먼저 넣었으면 고치기, 상대가 먼저 넣었으면 확인
		if (w.state() != WarState.SCHEDULED && w.state() != WarState.REPORTING) {
			throw new ApiException(HttpStatus.CONFLICT, "WAR_NOT_REPORTABLE", "결과를 입력할 수 있는 경기가 아닙니다");
		}
		if (Instant.now().isBefore(w.startsAt())) {
			throw new ApiException(HttpStatus.CONFLICT, "WAR_NOT_STARTED", "경기 시각이 지나야 결과를 입력할 수 있습니다");
		}
		String score = WarRules.normalizeScore(w.format(), form == null ? null : form.score());
		if (score == null) {
			throw invalid(w.format() + " 에서 고를 수 있는 스코어가 아닙니다");
		}
		List<String> shots = access.screenshots(viewer, form.screenshots());
		wars.report(w.id(), s.sideA(), score);
		if (!shots.isEmpty()) {
			wars.insertEvidence(w.id(), s.team().id(), EvidenceKind.REPORT, null, shots);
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
		if (w == null || w.state() != WarState.REPORTING || w.autoConfirmAt() == null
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

}
