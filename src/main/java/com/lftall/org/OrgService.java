package com.lftall.org;

import static com.lftall.common.Forms.strip;
import static com.lftall.common.error.ApiException.invalid;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.common.Codes.Level;
import com.lftall.common.Codes.Region;
import com.lftall.common.ReviewStatus;
import com.lftall.common.error.ApiException;
import com.lftall.org.OrgDtos.OrgForm;
import com.lftall.org.OrgDtos.OrgListItem;
import com.lftall.org.OrgDtos.OrgProfile;
import com.lftall.org.OrgDtos.OrgSummary;
import com.lftall.org.OrgDtos.Page;
import com.lftall.org.OrgRepository.ListFilter;
import com.lftall.org.OrgRepository.OrgData;

/**
 * 구단 정보 · 인증 신청 (2026-10-12 결정, #15)
 * - 구단 줄은 ORG 가입 때 만들어짐 → POST /api/orgs 는 그 줄을 채움 (PLAYER 는 403 NOT_ORG, 역할 바꾸기 없음)
 * - 수정은 본인 구단만 (403 NOT_ORG_OWNER) · 로고는 내가 ORG_LOGO 로 올린 파일만 (400 INVALID_UPLOAD)
 * - 게임: gameTitles 가 오면 덮어씀, game 하나만 오면 대표(맨 앞)로 옮기고 나머지는 유지
 * - 인증 신청: verify BUSINESS · LEAGUE + 내가 VERIFY_DOC 로 올린 서류. 대기 중이면 409, 반려 + 재제출 불가면 409,
 *   이미 인증된 구단도 409 (7-12 — 바꿀 게 있으면 문의). 막히면 구단 정보 저장도 같이 취소 (한 트랜잭션)
 * - 목록(7-12): 인증 안 된 구단도 보임(verified 로 구분) · 숨긴 구단 · 등록 전 구단은 뺌 · 모집 중 공고 많은 순
 * - 공개 프로필: 숨긴 구단은 본인 말고 404 · 비로그인이면 discord · email 뺌 · 인증 서류는 안 넣음
 * - 승인 · 반려(관리자)는 6단계
 * - 저장 규칙 · 인증 신청은 OrgWriter, 응답 모양은 OrgViews
 * - 관리자 수정 (#100) · 숨김 (#193) · 대신 만든 구단 (#110)은 OrgAdminService. 목록 · 프로필에 managed 표시, 인증 표시 없음
 */
@Service
public class OrgService {
	private static final int MAX_PAGE_SIZE = 50;

	private final OrgRepository orgs;
	private final OrgWriter writer;
	private final OrgViews views;

	public OrgService(OrgRepository orgs, OrgWriter writer, OrgViews views) {
		this.orgs = orgs;
		this.writer = writer;
		this.views = views;
	}

	/** GET /api/orgs?game=&level=&q=&page=&size= — 누구나 */
	@Transactional(readOnly = true)
	public Page<OrgListItem> list(String game, String level, String q, int page, int size) {
		if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
			throw invalid("page 는 0 이상, size 는 1~" + MAX_PAGE_SIZE + " 입니다");
		}
		String g = strip(game);
		String l = strip(level);
		if (l != null && !"all".equals(l) && !Level.valid(l)) {
			throw invalid("level 은 PRO · AMATEUR 입니다");
		}
		String query = strip(q);
		if (query != null && query.length() > 100) {
			throw invalid("검색어는 100자까지입니다");
		}
		var filter = new ListFilter(g == null || "all".equals(g) ? null : OrgWriter.game(g), "all".equals(l) ? null : l, query);
		var content = orgs.search(filter, page, size).stream().map(r -> {
			OrgData o = r.org();
			return new OrgListItem(o.id.toString(), o.name, Region.valueOf(o.region).label(), OrgViews.gameLabels(o), o.verified,
					o.logoUrl, o.level, r.openPostings(), o.managed ? true : null);
		}).toList();
		return new Page<>(content, page, size, orgs.count(filter));
	}

	/** GET /api/orgs/me */
	@Transactional(readOnly = true)
	public OrgSummary me(AuthSession viewer) {
		OrgData o = myOrg(viewer);
		boolean hidden = o.hiddenAt != null;
		return new OrgSummary(o.id.toString(), o.name, o.region == null ? "" : Region.valueOf(o.region).label(),
				OrgViews.gameLabels(o), o.verified, o.logoUrl, verification(o), hidden ? true : null,
				hidden ? o.hiddenReason : null);
	}

	/** 인증 배지가 있으면 VERIFIED, 없으면 마지막 신청 상태 (PENDING · REJECTED), 낸 적 없으면 NONE */
	private String verification(OrgData o) {
		if (o.verified) {
			return "VERIFIED";
		}
		return orgs.lastVerification(o.id).map(v -> v.status() == ReviewStatus.APPROVED ? "VERIFIED" : v.status().name())
				.orElse("NONE");
	}

	/** GET /api/orgs/{id} ({id} 자리에 me 도 됨) */
	@Transactional(readOnly = true)
	public OrgProfile get(String id, AuthSession viewer) {
		OrgData o = find(id, viewer);
		boolean owner = viewer != null && viewer.userId().equals(o.ownerUserId);
		if (o.hiddenAt != null && !owner) {
			throw ApiException.notFound();
		}
		return views.profile(o, viewer != null);
	}

	/** POST /api/orgs — ORG 가입 때 만든 내 구단 줄을 채움 */
	@Transactional
	public String register(AuthSession viewer, OrgForm form) {
		return writer.save(myOrg(viewer), viewer.userId(), form, false);
	}

	/** PATCH /api/orgs/{id} — 본인 구단만 */
	@Transactional
	public String update(String id, AuthSession viewer, OrgForm form) {
		OrgData o = find(id, viewer);
		if (viewer.role() != User.Role.ORG) {
			throw notOrg();
		}
		if (!viewer.userId().equals(o.ownerUserId)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_ORG_OWNER", "내 구단만 수정할 수 있습니다");
		}
		return writer.save(o, viewer.userId(), form, false);
	}

	// ─────────── 안쪽 ───────────

	private OrgData find(String id, AuthSession viewer) {
		if ("me".equals(id)) {
			if (viewer == null) {
				throw ApiException.unauthorized();
			}
			return myOrg(viewer);
		}
		UUID uuid;
		try {
			uuid = UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
		return orgs.findById(uuid).orElseThrow(ApiException::notFound);
	}

	/** 로그인한 구단. ORG 가 아니거나 구단 줄이 없으면 403 NOT_ORG */
	private OrgData myOrg(AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		if (viewer.role() != User.Role.ORG) {
			throw notOrg();
		}
		return orgs.findByOwner(viewer.userId()).orElseThrow(OrgService::notOrg);
	}

	private static ApiException notOrg() {
		return new ApiException(HttpStatus.FORBIDDEN, "NOT_ORG", "구단 계정만 쓸 수 있습니다");
	}

}
