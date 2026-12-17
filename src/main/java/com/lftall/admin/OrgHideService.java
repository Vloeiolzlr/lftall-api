package com.lftall.admin;

import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.admin.MemberDtos.OrgHideBody;
import com.lftall.org.OrgAdminService;
import com.lftall.org.OrgAdminService.HideTarget;

/**
 * 관리자 구단 숨기기 · 다시 보이기 (#193) — {id} = 구단 계정 회원 id. 모든 관리자.
 * 숨긴 구단은 구단 목록 · 구단 페이지 · 그 구단 공고(목록 · 상세 · 지원)에서 빠지고 새 공고는 409 ORG_HIDDEN.
 * 숨김 알림은 스위치와 상관없이 사이트 + DM + 이메일, 다시 보이기는 사이트 알림
 */
@Service
public class OrgHideService {

	private final OrgAdminService orgs;
	private final AuditLog audit;
	private final ApplicationEventPublisher events;

	public OrgHideService(OrgAdminService orgs, AuditLog audit, ApplicationEventPublisher events) {
		this.orgs = orgs;
		this.audit = audit;
		this.events = events;
	}

	@Transactional
	public void hide(Admin admin, UUID memberId, OrgHideBody body, String ip) {
		HideTarget t = orgs.hideTarget(memberId);
		String reason = body.reason().strip();
		orgs.hide(t.orgId(), reason);
		audit.write(admin, entry("구단 숨김", Tone.hide, memberId, t, join(reason, body.memo())), ip);
		events.publishEvent(new AdminEvents.OrgHidden(memberId, true, reason, admin.userId()));
	}

	@Transactional
	public void unhide(Admin admin, UUID memberId, String memo, String ip) {
		HideTarget t = orgs.hideTarget(memberId);
		orgs.unhide(t.orgId());
		audit.write(admin, entry("구단 다시 보이기", Tone.approve, memberId, t, join(null, memo)), ip);
		events.publishEvent(new AdminEvents.OrgHidden(memberId, false, null, admin.userId()));
	}

	private static Entry entry(String action, Tone tone, UUID memberId, HideTarget t, String note) {
		return new Entry(action, Category.CONTENT, tone, "USER", memberId.toString(), "구단 · " + t.name(), note,
				"members");
	}

	/** 사유 — 메모 (둘 다 없으면 null) */
	private static String join(String reason, String memo) {
		String m = memo == null || memo.isBlank() ? null : memo.strip();
		if (reason == null) {
			return m;
		}
		return m == null ? reason : reason + " — " + m;
	}

}
