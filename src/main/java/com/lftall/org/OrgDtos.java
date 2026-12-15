package com.lftall.org;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 구단 응답 · 요청 모양 — 프론트 src/lib/api.ts 의 OrgSummary, src/lib/types.ts 의 OrgProfile · OrgSection,
 * src/components/me/OrgOnboardingForm.tsx 의 OrgFormValues(+ logoUrl · verifyFileUrl) 와 필드 이름 · 선택 여부를 같게
 */
public final class OrgDtos {

	private OrgDtos() {
	}

	/**
	 * OrgSummary — GET /api/orgs/me. region · gameTitles 는 표시값("한국" · "오버워치 2").
	 * verification = 인증 상태 (7-12): NONE(낸 적 없음) · PENDING(심사 중) · VERIFIED · REJECTED.
	 * hidden · hiddenReason = 운영팀이 숨긴 구단일 때만 (#193)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record OrgSummary(
			String orgId,
			String name,
			String region,             // 아직 안 정했으면 ""
			List<String> gameTitles,
			boolean verified,
			String logoUrl,            // 없으면 빠짐
			String verification,
			Boolean hidden,            // 숨겼을 때만 true, 아니면 빠짐
			String hiddenReason) {     // 숨긴 사유 (숨겼을 때만)
	}

	/**
	 * 구단 목록 한 줄 — GET /api/orgs (7-12). OrgSummary 와 같은 표시값 + level · openPostings.
	 * level = PRO(TIER1 · TIER2) · AMATEUR, openPostings = 지금 모집 중인 공고 수,
	 * managed = 운영자가 대신 만든 미가입 구단 (#110, 아니면 빠짐)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record OrgListItem(
			String orgId,
			String name,
			String region,
			List<String> gameTitles,
			boolean verified,
			String logoUrl,            // 없으면 빠짐
			String level,
			int openPostings,
			Boolean managed) {
	}

	/** Page<T> — src/lib/api.ts (posting.PostingDtos.Page 와 같은 모양) */
	public record Page<T>(List<T> content, int page, int size, long totalElements) {
	}

	/**
	 * OrgProfile — GET /api/orgs/{id}. 타입 주석대로 region · league 는 코드(KR · TIER1),
	 * gameTitle 은 대표 게임(games 첫 번째) 표시값. 비로그인이면 discord · email 빠짐. 인증 서류는 넣지 않음.
	 * managed = 운영자가 대신 만든 미가입 구단 (#110, 아니면 빠짐) — 연락처 없이 links 만
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record OrgProfile(
			String orgId,
			String name,
			boolean verified,
			String level,              // PRO · AMATEUR
			String gameTitle,
			List<String> gameTitles,   // 종목 전부 표시값 (#134), gameTitle 은 그 첫 번째
			String region,             // KR · ASIA · NA · EU
			String founded,
			String league,             // TIER1 · TIER2 · AMATEUR
			int rosterSize,
			int staffSize,
			String intro,
			String discord,
			String email,
			String logoUrl,
			List<OrgSection> sections,
			List<OrgLink> links,
			Boolean managed) {
	}

	/** OrgSection — items 가 있으면 목록, 없으면 body 문단 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record OrgSection(String heading, String body, List<String> items) {
	}

	/** OrgProfile.links 한 줄 { kind, label, url? } — 폼엔 label 이 없어서 저장할 때 kind 를 넣음 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record OrgLink(String kind, String label, String url) {
	}

	/**
	 * POST /api/orgs · PATCH /api/orgs/{id} 요청 = OrgFormValues + logoUrl · verifyFileUrl.
	 * - game(주 종목 하나, 지금 폼) 또는 gameTitles(여러 개, 나중 폼) — gameTitles 가 오면 그걸로 덮어씀
	 * - level 은 받기만 하고 league 로 정함 (TIER1 · TIER2 → PRO, AMATEUR → AMATEUR)
	 * - logoUrl 이 없거나 null 이면 그대로, "" 이면 지움
	 * - verify 가 BUSINESS · LEAGUE 면 verifyFileUrl(내가 올린 VERIFY_DOC)로 인증 신청
	 */
	public record OrgForm(
			String name,
			String level,
			String game,
			List<String> gameTitles,
			String league,
			String region,
			String founded,
			String intro,
			String discord,
			String email,
			List<FormLink> links,
			String verify,             // BUSINESS · LEAGUE · LATER
			String verifyRef,          // 사업자등록번호 · 리그 시즌 (선택)
			String logoUrl,
			String verifyFileUrl) {
	}

	/** 폼의 채널 한 줄 { id, kind, url } — id 는 화면용이라 무시 */
	public record FormLink(String kind, String url) {
	}

	/** 저장 응답 { orgId } */
	public record Saved(String orgId) {
	}

}
