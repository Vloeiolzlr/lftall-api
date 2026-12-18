package com.lftall.war;

import static com.lftall.common.Ids.uuid;
import static com.lftall.common.error.ApiException.invalid;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.error.ApiException;
import com.lftall.upload.OwnedUploads;
import com.lftall.upload.UploadPurpose;
import com.lftall.war.WarRepository.TeamRow;
import com.lftall.war.WarRepository.WarRow;

/** 대전 당사자 확인 · 스크린샷 검사 (#225) — 대전 · 결과 · 일정 변경 · 노쇼 · 소명이 같이 씀 */
@Component
class WarAccess {

	private static final int SCREENSHOTS_MAX = 5;

	private final WarRepository wars;
	private final OwnedUploads owned;

	WarAccess(WarRepository wars, OwnedUploads owned) {
		this.wars = wars;
		this.owned = owned;
	}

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
		for (String u : urls) {
			owned.requireOwnPublic(viewer.userId(), UploadPurpose.WAR_SHOT, u, "직접 올린 결과 스크린샷만 쓸 수 있습니다");
		}
		return List.copyOf(urls);
	}

}
