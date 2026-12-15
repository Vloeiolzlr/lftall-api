package com.lftall.posting;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.lftall.application.ApplyQuestions.Question;

/**
 * 공고 응답 · 요청 모양 — 프론트 src/lib/types.ts 의 JobPosting · JobPostingDetail · PostingSection,
 * src/components/postings/PostingForm.tsx 의 PostingFormValues 와 필드 이름 · 선택 여부를 같게
 */
public final class PostingDtos {

	private PostingDtos() {
	}

	/**
	 * JobPosting.org — Pick<Organization, "orgId" | "name" | "logoUrl" | "verified" | "managed">.
	 * managed = 운영자가 대신 올린 공고의 구단 (#110), 아니면 빠짐
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record OrgBrief(String orgId, String name, String logoUrl, boolean verified, Boolean managed) {
	}

	/**
	 * JobPosting (목록 카드). deadline 은 날짜만("2026-10-31"), 상시모집이면 빠짐.
	 * views · applicantCount · hasNewApplicants 는 내 공고(/api/orgs/me/postings)에서만 들어감 (구단 관리 화면이 씀).
	 * applicantCount = 취소 안 한 지원 수, hasNewApplicants = 그중 24시간 안에 들어온 지원이 있음.
	 * positions = 모집 포지션 전부 (#121), position = 그 첫 번째 (예전 화면용)
	 * employmentDetail = 고용 형태 '기타' 의 직접 입력 내용, 아니면 빠짐
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record JobPosting(
			String postingId,
			OrgBrief org,
			String title,
			String gameTitle,       // "오버워치 2"
			String kind,            // PLAYER · STAFF
			String position,
			List<String> positions,
			String requiredTier,    // 선수는 요구 티어, 스태프는 요구 경력
			String employmentType,  // 정규 · 계약 · 트라이아웃 · 기타
			String employmentDetail, // 기타일 때 직접 쓴 내용, 아니면 빠짐
			String level,           // PRO · AMATEUR
			String region,          // "한국"
			String description,
			String status,          // OPEN · CLOSED (마감일이 지났으면 CLOSED)
			LocalDate deadline,
			Instant createdAt,
			Long views,
			Integer applicantCount,
			Boolean hasNewApplicants) {
	}

	/**
	 * JobPostingDetail.org — Organization. discord · email(공고 연락처)은 비로그인이면 빠짐.
	 * managed = 운영자가 대신 만든 구단 (#110), 아니면 빠짐
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Organization(
			String orgId,
			String name,
			List<String> gameTitles,
			String region,
			String logoUrl,
			boolean verified,
			String founded,
			String roster,          // 구단 단계에서 채움
			String titles,          // 구단 단계에서 채움
			String discord,
			String email,
			Boolean managed) {
	}

	/** 상세 설명 블록 — text · list · image */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record PostingSection(String heading, String kind, List<String> items, String body, String imageUrl,
			String caption) {
	}

	/** JobPostingDetail.otherPostings 한 줄 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record OtherPosting(String postingId, String title, String position, List<String> positions,
			String employmentType, LocalDate deadline, String status) {
	}

	/**
	 * GET /api/postings/{id} — JobPosting + org(Organization) · sections · views · otherPostings
	 * + questions (지원서 질문, 없으면 빈 배열 — #102)
	 * + 대신 올린 공고(org.managed)만 sourceUrl(팀이 올린 원문) · externalApplyUrl("지원하러 가기" 주소) (#110)
	 * + translateEn = 글쓴이가 영어 번역을 켰는지 (#199)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record JobPostingDetail(
			String postingId,
			Organization org,
			String title,
			String gameTitle,
			String kind,
			String position,
			List<String> positions,
			String requiredTier,
			String employmentType,
			String employmentDetail,
			String level,
			String region,
			String description,
			String status,
			LocalDate deadline,
			Instant createdAt,
			List<PostingSection> sections,
			long views,
			List<OtherPosting> otherPostings,
			List<Question> questions,
			String sourceUrl,
			String externalApplyUrl,
			Boolean translateEn) {
	}

	/** 대신 올린 공고 칸 (#110). permissionNote = 허락받은 곳 · 날짜 (관리자만 봄) */
	public record ManagedExtra(String externalApplyUrl, String sourceUrl, String permissionNote) {
	}

	/** 관리자 수정 화면용 — 상세 + 허락 메모 (#110) */
	public record ManagedPosting(JobPostingDetail posting, String permissionNote) {
	}

	/** Page<T> — src/lib/api.ts */
	public record Page<T>(List<T> content, int page, int size, long totalElements) {
	}

	/** POST · PATCH 응답 { postingId } */
	public record Saved(String postingId) {
	}

	/**
	 * POST · PATCH 요청 = PostingFormValues (+ status, 무시).
	 * game · region 은 표시값("오버워치 2" · "한국")과 코드(OW2 · KR) 둘 다 받음.
	 * position · tier 의 "all" 은 고르지 않음. always 면 deadline 무시(상시모집).
	 * questions = 지원서 질문 (#102). 빠지면(null) 수정할 때 원래 질문 그대로
	 * positions = 모집 포지션 여러 개 (#121). 빠지면(null) [position] — 예전 화면
	 * employmentDetail = 고용 형태가 '기타' 일 때 직접 쓴 내용 (필수, 200자까지). 다른 고용 형태면 무시
	 * translateEn = 「해외 지원자도 받기 (영어 번역)」 (#199). 빠지면(null) 만들 때는 끔, 수정할 때는 원래 값 그대로
	 */
	public record PostingForm(
			String title,
			String level,
			@JsonAlias("gameTitle") String game,
			String kind,
			String position,
			List<String> positions,
			String tier,
			String career,
			String employmentType,
			String employmentDetail,
			String region,
			String deadline,
			Boolean always,
			String discord,
			String email,
			List<Block> blocks,
			List<Question> questions,
			Boolean translateEn) {
	}

	/** 폼 블록. id · file 같은 화면용 키는 무시 */
	public record Block(String kind, String heading, String body, List<String> items, String imageUrl,
			String caption) {
	}

}
