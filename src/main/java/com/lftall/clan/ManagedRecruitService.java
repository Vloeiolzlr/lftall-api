package com.lftall.clan;

import static com.lftall.common.Texts.blank;
import static com.lftall.common.error.ApiException.invalid;

import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.clan.ClanRepository.ClanRow;
import com.lftall.clan.RecruitDtos.ManagedRecruit;
import com.lftall.clan.RecruitDtos.RecruitForm;
import com.lftall.clan.RecruitRepository.RecruitData;
import com.lftall.clan.RecruitRepository.RecruitRow;
import com.lftall.common.error.ApiException;

/**
 * 운영자가 대신 올린 모집 글 (#112) — 대신 만든 클랜(managed)에 관리자만 쓰기 · 수정 · 마감 · 삭제 (권한 확인은 admin.ManagedController).
 * 같은 폼 검사 + 원문 링크(선택, https) · 허락 메모(필수, 관리자만). 마감일 기준 시간대 · 이미지는 그 관리자 회원 것
 */
@Service
public class ManagedRecruitService {

	private final RecruitRepository recruits;
	private final ClanRepository clans;
	private final RecruitForms forms;
	private final RecruitViews views;

	public ManagedRecruitService(RecruitRepository recruits, ClanRepository clans, RecruitForms forms, RecruitViews views) {
		this.recruits = recruits;
		this.clans = clans;
		this.forms = forms;
		this.views = views;
	}

	/**
	 * 대신 만든 클랜에 글 쓰기 (recruitId = null) · 고치기. 같은 폼 검사 + 원문 링크 · 허락 메모.
	 * 대신 만든 클랜이 아니면 404, 게시 중 글이 이미 있으면 409 RECRUIT_ALREADY_OPEN, 마감된 글은 409 RECRUIT_CLOSED
	 */
	@Transactional
	public String saveManaged(UUID clanId, UUID recruitId, RecruitForm f, String sourceUrl, String permissionNote,
			UUID adminUserId) {
		ClanRow clan = recruitId == null
				? clans.findById(clanId).filter(ClanRow::managed).orElseThrow(ApiException::notFound)
				: managedClanOf(recruitId);
		RecruitRow before = recruitId == null ? null : views.ownRecruit(clan, recruitId.toString());
		if (before != null && before.status() == RecruitStatus.CLOSED) {
			throw new ApiException(HttpStatus.CONFLICT, "RECRUIT_CLOSED", "마감된 모집 글은 고칠 수 없습니다. 새로 써 주세요");
		}
		String source = blank(sourceUrl) ? null : sourceUrl.strip();
		if (source != null && (source.length() > 500 || !source.matches("(?i)^https?://\\S+$"))) {
			throw invalid("원문 링크(sourceUrl)는 500자까지의 http(s) 주소여야 합니다");
		}
		String note = blank(permissionNote) ? null : permissionNote.strip();
		if (note == null || note.length() > 500) {
			throw invalid("허락 메모(permissionNote)는 1~500자입니다 (허락받은 곳 · 날짜)");
		}
		RecruitData d = forms.data(f, adminUserId, before);
		UUID id;
		try {
			if (d.status() == RecruitStatus.OPEN) {
				recruits.closeExpired(clan.id());
			}
			if (before == null) {
				id = recruits.insert(clan.id(), null, d);
			}
			else {
				recruits.update(before.id(), d);
				id = before.id();
			}
		}
		catch (DuplicateKeyException e) {
			throw new ApiException(HttpStatus.CONFLICT, "RECRUIT_ALREADY_OPEN",
					"게시 중인 모집 글이 이미 있습니다. 먼저 마감해 주세요");
		}
		recruits.setManagedExtra(id, source, note);
		return id.toString();
	}

	/** 관리자 수정 화면 — 상세(숨김 · 마감 · 임시저장도) + 허락 메모. 대신 올린 글이 아니면 404 */
	@Transactional(readOnly = true)
	public ManagedRecruit managedDetail(UUID recruitId) {
		ClanRow c = managedClanOf(recruitId);
		RecruitRow r = views.ownRecruit(c, recruitId.toString());
		return new ManagedRecruit(views.detail(r, c, r.views(), false, false), r.permissionNote());
	}

	/** 대신 올린 글 마감 — 게시 중인 글만 (409 RECRUIT_NOT_OPEN). 제목을 돌려줌 (처리 기록용) */
	@Transactional
	public String closeManaged(UUID recruitId) {
		RecruitRow r = views.ownRecruit(managedClanOf(recruitId), recruitId.toString());
		if (r.status() != RecruitStatus.OPEN) {
			throw new ApiException(HttpStatus.CONFLICT, "RECRUIT_NOT_OPEN", "게시 중인 모집 글만 마감할 수 있습니다");
		}
		recruits.close(r.id());
		return r.title();
	}

	/** 대신 올린 글 삭제 (숨김 처리 — 가입 신청이 없어서 정리할 것도 없음). 제목을 돌려줌 (처리 기록용) */
	@Transactional
	public String deleteManaged(UUID recruitId) {
		RecruitRow r = views.ownRecruit(managedClanOf(recruitId), recruitId.toString());
		recruits.delete(r.id());
		return r.title();
	}

	/** 대신 올린 글의 클랜 (지운 글 · 일반 클랜 글이면 404) */
	private ClanRow managedClanOf(UUID recruitId) {
		RecruitRow r = recruits.find(recruitId).orElseThrow(ApiException::notFound);
		return clans.findById(r.clanId()).filter(ClanRow::managed).orElseThrow(ApiException::notFound);
	}

}
