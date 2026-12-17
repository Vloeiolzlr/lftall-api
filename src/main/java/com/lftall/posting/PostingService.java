package com.lftall.posting;

import static com.lftall.common.Ids.uuid;

import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.application.ApplyQuestions;
import com.lftall.auth.User;
import com.lftall.common.error.ApiException;
import com.lftall.posting.PostingDtos.ManagedExtra;
import com.lftall.posting.PostingDtos.ManagedPosting;
import com.lftall.posting.PostingDtos.PostingForm;
import com.lftall.posting.PostingDtos.Saved;
import com.lftall.posting.PostingRepository.OrgData;
import com.lftall.posting.PostingRepository.PostingData;
import com.lftall.translate.TranslationRepository.Target;
import com.lftall.translate.TranslationService;

/**
 * 공고 (2026-10-11 결정, #11)
 * - 등록은 ORG(구단 줄이 있는 계정)만, 수정 · 삭제 · 마감 · 다시 모집은 그 공고를 올린 구단만
 * - 마감일은 날짜 + 올린 사람 시간대로 저장. 마감일 당일까지 모집하고 다음 날 0시(그 시간대)에 마감
 * - 마감일이 지난 공고는 읽을 때 CLOSED (자동 마감 작업은 나중에)
 * - 목록 · 상세 · 맞는 공고는 PostingQueryService, 폼 검사는 PostingForms
 * - 지원서 질문(questions)은 ApplyQuestions 규칙으로 검사해서 저장, 상세에 그대로 (#102)
 * - 대신 올린 공고 (#110): 관리자만 대신 만든 구단(managed)에 등록 · 수정. 같은 폼 검사 + 지원 링크(필수, https · mailto)
 *   · 원문 링크(선택, https) · 허락 메모(필수, 관리자만). 연락처는 없어도 됨. 상세에 org.managed · 두 링크
 * - 여러 포지션 (#121): positions 1~10개 · 중복 없이 · 각 30자. position 칸은 첫 포지션.
 *   목록 ?position= · 맞는 공고는 그중 하나라도 같으면
 */
@Service
public class PostingService {

	private final PostingRepository postings;
	private final PostingForms forms;
	private final PostingQueryService queries;
	private final TranslationService translations;

	public PostingService(PostingRepository postings, PostingForms forms, PostingQueryService queries,
			TranslationService translations) {
		this.postings = postings;
		this.forms = forms;
		this.queries = queries;
		this.translations = translations;
	}

	/** POST /api/postings */
	@Transactional
	public Saved create(PostingForm form, AuthSession viewer) {
		OrgData org = forms.myOrg(viewer);
		if (org.hiddenAt() != null) { // 운영팀이 숨긴 구단 → 올려도 안 보이니 막음 (#193)
			throw new ApiException(HttpStatus.CONFLICT, "ORG_HIDDEN", "운영팀이 비공개 처리한 구단이라 공고를 올릴 수 없어요");
		}
		if (org.region() == null) { // 구단 정보 폼을 아직 저장 안 함 → 가입 때 이름만 있는 구단이 공고로 공개되지 않게 (#191)
			throw new ApiException(HttpStatus.CONFLICT, "ORG_PROFILE_REQUIRED", "구단 정보를 먼저 저장해 주세요");
		}
		PostingData p = new PostingData();
		p.orgId = org.id();
		forms.fill(p, form, viewer.userId(), null, false);
		UUID id = postings.insert(p);
		translate(id, p.orgId, Boolean.TRUE.equals(form.translateEn()));
		return new Saved(id.toString());
	}

	/** PATCH /api/postings/{id} — 폼 전체를 다시 저장 (모집 상태 · 조회수는 그대로) */
	@Transactional
	public Saved update(String id, PostingForm form, AuthSession viewer) {
		PostingData p = findOwned(id, viewer);
		Instant oldClosesAt = p.closesAt;
		forms.fill(p, form, viewer.userId(), p, false);
		postings.update(p);
		reopenIfExtended(p, oldClosesAt);
		translate(p.id, p.orgId, form.translateEn() == null ? p.translateEn : form.translateEn());
		return new Saved(p.id.toString());
	}

	/** 관리자: 대신 만든 구단에 공고 등록 (#110). 구단이 없거나 대신 만든 구단이 아니면 404 */
	@Transactional
	public Saved createManaged(UUID orgId, PostingForm form, ManagedExtra extra, UUID adminUserId) {
		OrgData org = postings.findOrg(orgId).filter(OrgData::managed).orElseThrow(ApiException::notFound);
		PostingData p = new PostingData();
		p.orgId = org.id();
		forms.fill(p, form, adminUserId, null, true);
		PostingForms.managed(p, extra);
		UUID saved = postings.insert(p);
		translate(saved, p.orgId, Boolean.TRUE.equals(form.translateEn()));
		return new Saved(saved.toString());
	}

	/** 관리자: 대신 올린 공고 수정 (#110). 대신 올린 공고가 아니면 404 */
	@Transactional
	public Saved updateManaged(UUID id, PostingForm form, ManagedExtra extra, UUID adminUserId) {
		PostingData p = findManaged(id);
		Instant oldClosesAt = p.closesAt;
		forms.fill(p, form, adminUserId, p, true);
		PostingForms.managed(p, extra);
		postings.update(p);
		reopenIfExtended(p, oldClosesAt);
		translate(p.id, p.orgId, form.translateEn() == null ? p.translateEn : form.translateEn());
		return new Saved(p.id.toString());
	}

	/** 관리자 수정 화면: 숨김이어도 보임 · 조회수 안 오름 · 연락처 · 허락 메모 포함 (#110) */
	@Transactional(readOnly = true)
	public ManagedPosting managedDetail(UUID id) {
		PostingData p = findManaged(id);
		OrgData org = postings.findOrg(p.orgId).orElseThrow(ApiException::notFound);
		return new ManagedPosting(queries.detail(p, org, true), p.permissionNote);
	}

	/** DELETE /api/postings/{id} — 받은 지원도 함께 지워짐 */
	@Transactional
	public void delete(String id, AuthSession viewer) {
		PostingData p = findOwned(id, viewer);
		postings.delete(p.id);
		translations.remove(Target.POSTING, p.id);
		translations.enqueue(Target.ORG, p.orgId); // 번역 켠 공고가 없어졌으면 구단 소개 번역도 지움
	}

	/**
	 * 영어 번역 켜기 · 끄기 저장 + 번역 줄에 넣기 (#199). 켜면 저장할 때마다 줄에 넣음 (바뀐 칸만 번역됨).
	 * 구단 소개는 번역 켠 공고가 있을 때만 번역 → 구단도 줄에 넣어 다시 판단
	 */
	private void translate(UUID id, UUID orgId, boolean on) {
		postings.setTranslateEn(id, on);
		if (on) {
			translations.enqueue(Target.POSTING, id);
		} else {
			translations.remove(Target.POSTING, id);
		}
		translations.enqueue(Target.ORG, orgId);
	}

	/** PATCH /api/postings/{id}/close */
	@Transactional
	public void close(String id, AuthSession viewer) {
		postings.close(findOwned(id, viewer).id);
	}

	/** PATCH /api/postings/{id}/reopen — 마감일이 지났으면 마감일부터 바꿔야 함 */
	@Transactional
	public void reopen(String id, AuthSession viewer) {
		PostingData p = findOwned(id, viewer);
		if (p.closesAt != null && !p.closesAt.isAfter(Instant.now())) {
			throw PostingForms.deadlinePassed();
		}
		postings.reopen(p.id);
	}

	/** 내 구단 공고만. 없으면 404, 남의 것이면 403 NOT_POSTING_OWNER */
	private PostingData findOwned(String id, AuthSession viewer) {
		PostingData p = postings.findById(uuid(id)).orElseThrow(ApiException::notFound);
		if (viewer.role() != User.Role.ORG || !viewer.userId().equals(p.ownerUserId)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_POSTING_OWNER", "우리 구단 공고만 바꿀 수 있습니다");
		}
		return p;
	}

	/** 수정 저장 뒤: 마감일이 지나서 닫힌 공고인데 마감일을 미뤘거나 상시로 바꿨으면 다시 모집 (#140) */
	private void reopenIfExtended(PostingData p, Instant oldClosesAt) {
		if (oldClosesAt != null && !oldClosesAt.equals(p.closesAt)) {
			postings.reopenIfExpiryClosed(p.id, oldClosesAt);
		}
	}

	/** 대신 올린 공고만. 없거나 일반 구단 공고면 404 */
	private PostingData findManaged(UUID id) {
		return postings.findById(id).filter(p -> p.orgManaged).orElseThrow(ApiException::notFound);
	}

}
