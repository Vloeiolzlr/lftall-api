package com.lftall.org;

import static com.lftall.common.Forms.need;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.common.error.ApiException;
import com.lftall.org.OrgDtos.OrgForm;
import com.lftall.org.OrgDtos.OrgProfile;
import com.lftall.org.OrgRepository.OrgData;

/**
 * 관리자용 구단 (권한 확인은 admin 컨트롤러)
 * - 회원 관리 (#100): 그 회원의 구단 보기 · 고치기 (같은 칸 전부, 인증 신청 칸은 무시, 로고는 지우기만)
 * - 숨김 · 해제 (#193)
 * - 대신 만든 구단 (#110): 같은 칸 검사, 연락처(discord · email)는 안 받음(공개 links 만), 로고는 그 관리자가 ORG_LOGO 로 올린 파일, 인증 신청 없음
 */
@Service
public class OrgAdminService {

	private final OrgRepository orgs;
	private final OrgWriter writer;
	private final OrgViews views;

	public OrgAdminService(OrgRepository orgs, OrgWriter writer, OrgViews views) {
		this.orgs = orgs;
		this.writer = writer;
		this.views = views;
	}

	/** 관리자 구단 숨김 · 해제 대상 (#193). 숨김 상태는 바꾸기 전 값 */
	public record HideTarget(UUID orgId, String name, Instant hiddenAt, String hiddenReason) {
	}

	/** 회원(구단 계정)의 구단. 없으면 404 */
	@Transactional(readOnly = true)
	public HideTarget hideTarget(UUID ownerUserId) {
		OrgData o = orgs.findByOwner(ownerUserId).orElseThrow(ApiException::notFound);
		return new HideTarget(o.id, o.name, o.hiddenAt, o.hiddenReason);
	}

	/** 숨김 (#193). 이미 숨겼으면 409 ALREADY_HIDDEN */
	@Transactional
	public void hide(UUID orgId, String reason) {
		if (orgs.hide(orgId, reason) == 0) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_HIDDEN", "이미 숨긴 구단입니다");
		}
	}

	/** 다시 보이기 (#193). 숨긴 게 아니면 409 NOT_HIDDEN */
	@Transactional
	public void unhide(UUID orgId) {
		if (orgs.unhide(orgId) == 0) {
			throw new ApiException(HttpStatus.CONFLICT, "NOT_HIDDEN", "숨긴 구단이 아닙니다");
		}
	}

	/** 관리자 회원 관리 — 그 회원의 구단 (연락처까지, 숨김이어도). 구단이 아니면 빈 값 (#100) */
	@Transactional(readOnly = true)
	public Optional<OrgProfile> adminGet(UUID ownerUserId) {
		return orgs.findByOwner(ownerUserId).map(o -> views.profile(o, true));
	}

	/** 관리자 회원 관리 — 구단 수정과 같은 칸 · 같은 검사, 인증 신청은 안 함, 로고는 지우기만 (#100) */
	@Transactional
	public OrgProfile adminUpdate(UUID ownerUserId, OrgForm form) {
		OrgData o = orgs.findByOwner(ownerUserId).orElseThrow(ApiException::notFound);
		writer.save(o, ownerUserId, form, true);
		return views.profile(orgs.findById(o.id).orElseThrow(), true);
	}

	/** 관리자: 대신 만든 구단 만들기 (#110). adminUserId = 로고를 올린 관리자 */
	@Transactional
	public String managedCreate(OrgForm form, UUID adminUserId) {
		String name = need(form == null ? null : form.name(), 50, "구단명(name)");
		OrgData o = orgs.findById(orgs.insertManaged(name)).orElseThrow();
		return writer.save(o, adminUserId, form, true);
	}

	/** 관리자: 대신 만든 구단 고치기 (#110). 대신 만든 구단이 아니면 404 */
	@Transactional
	public OrgProfile managedUpdate(UUID orgId, OrgForm form, UUID adminUserId) {
		OrgData o = orgs.findById(orgId).filter(x -> x.managed).orElseThrow(ApiException::notFound);
		writer.save(o, adminUserId, form, true);
		return views.profile(orgs.findById(o.id).orElseThrow(), true);
	}

	/** 관리자: 대신 만든 구단 전부 (#110) — 숨김 포함, 최근 만든 순 */
	@Transactional(readOnly = true)
	public List<OrgProfile> managedList() {
		return orgs.findManaged().stream().map(o -> views.profile(o, true)).toList();
	}

}
