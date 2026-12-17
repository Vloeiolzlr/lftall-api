package com.lftall.posting;

import static com.lftall.common.error.ApiException.invalid;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.application.ApplyQuestions;
import com.lftall.auth.User;
import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Region;
import com.lftall.common.Enums;
import com.lftall.common.error.ApiException;
import com.lftall.common.text.RichText;
import com.lftall.posting.PostingDtos.Block;
import com.lftall.posting.PostingDtos.ManagedExtra;
import com.lftall.posting.PostingDtos.PostingForm;
import com.lftall.posting.PostingDtos.PostingSection;
import com.lftall.posting.PostingRepository.OrgData;
import com.lftall.posting.PostingRepository.PostingData;
import com.lftall.upload.FileStorage;

import tools.jackson.databind.json.JsonMapper;

/**
 * 공고 폼 검사 → PostingData 에 채움 (구단 등록 · 수정, 관리자 대신 등록 #110 이 같이 씀) + 로그인한 구단 찾기.
 * 마감일은 날짜 + 올린 사람 시간대, 상세 블록 이미지는 그 사람이 POSTING_IMAGE 로 올린 것만, 여러 포지션 1~10개 (#121)
 */
@Component
class PostingForms {

	static final Set<String> EMPLOYMENT_TYPES = Set.of("정규", "계약", "트라이아웃", "기타");
	private static final int MAX_BLOCKS = 20;
	private static final int MAX_ITEMS = 30;
	private static final int MAX_POSITIONS = 10;

	private final PostingRepository postings;
	private final FileStorage storage;
	private final JsonMapper json;

	PostingForms(PostingRepository postings, FileStorage storage, JsonMapper json) {
		this.postings = postings;
		this.storage = storage;
		this.json = json;
	}

	/** 로그인한 구단. ORG 가 아니거나 구단 줄이 없으면 403 NOT_ORG */
	OrgData myOrg(AuthSession viewer) {
		if (viewer.role() != User.Role.ORG) {
			throw notOrg();
		}
		return postings.findOrgByOwner(viewer.userId()).orElseThrow(PostingForms::notOrg);
	}

	/** 대신 올린 공고 칸 검사 → p 에 채움 */
	static void managed(PostingData p, ManagedExtra extra) {
		if (extra == null) {
			throw invalid("지원 링크 · 허락 메모를 보내 주세요");
		}
		p.externalApplyUrl = need(extra.externalApplyUrl(), 500, "지원 링크(externalApplyUrl)");
		if (!p.externalApplyUrl.matches("(?i)^(https?://|mailto:)\\S+$")) {
			throw invalid("지원 링크(externalApplyUrl)는 http(s) 주소나 mailto: 메일 주소여야 합니다");
		}
		p.sourceUrl = max(extra.sourceUrl(), 500, "원문 링크(sourceUrl)");
		if (p.sourceUrl != null && !p.sourceUrl.matches("(?i)^https?://\\S+$")) {
			throw invalid("원문 링크(sourceUrl)는 http(s) 주소여야 합니다");
		}
		p.permissionNote = need(extra.permissionNote(), 500, "허락 메모(permissionNote)");
	}

	/**
	 * 폼 값 검사 → p 에 채움. userId = 올리는 사람 (마감일 시간대 · 이미지 주인), before = 수정 전 공고 (등록이면 null),
	 * managed = 대신 올린 공고 (연락처 없어도 됨)
	 */
	void fill(PostingData p, PostingForm f, UUID userId, PostingData before, boolean managed) {
		p.title = need(f.title(), 100, "공고 제목(title)");
		p.level = level(need(f.level(), 10, "레벨(level)"));
		p.game = game(choice(f.game(), "게임(game)"));
		p.kind = f.kind() == null ? PostingKind.PLAYER : kind(f.kind());
		p.positions = positions(f, p.kind == PostingKind.STAFF ? "직무" : "포지션");
		p.position = p.positions.getFirst();
		// 선수 공고는 요구 티어, 스태프 공고는 요구 경력이 requiredTier 자리에
		p.requiredTier = p.kind == PostingKind.STAFF ? max(f.career(), 30, "career")
				: "all".equals(strip(f.tier())) ? null : max(f.tier(), 30, "tier");
		p.employmentType = need(f.employmentType(), 10, "고용 형태(employmentType)");
		if (!EMPLOYMENT_TYPES.contains(p.employmentType)) {
			throw invalid("고용 형태(employmentType)는 정규 · 계약 · 트라이아웃 · 기타 중 하나입니다");
		}
		// '기타' 면 직접 쓴 내용 필수 (200자까지), 다른 고용 형태면 버림
		p.employmentDetail = "기타".equals(p.employmentType)
				? need(f.employmentDetail(), 200, "고용 형태 직접 입력(employmentDetail)")
				: null;
		p.region = region(choice(f.region(), "지역(region)"));
		deadline(p, f, userId, before);

		p.contactDiscord = max(f.discord(), 100, "discord");
		p.contactEmail = max(f.email(), 254, "email");
		if (p.contactDiscord == null && p.contactEmail == null && !managed) {
			throw invalid("디스코드나 이메일 중 하나는 반드시 남겨주세요");
		}
		if (p.contactEmail != null && !p.contactEmail.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
			throw invalid("이메일 형식이 아닙니다");
		}

		List<PostingSection> sections = sections(f.blocks(), userId,
				before == null ? List.of() : sections(before.sectionsJson));
		p.sectionsJson = json.writeValueAsString(sections);
		// 질문이 빠진 요청(옛 화면)은 원래 질문 그대로
		p.questionsJson = f.questions() != null ? json.writeValueAsString(ApplyQuestions.questions(f.questions()))
				: before != null ? before.questionsJson : "[]";
		// 목록 카드 설명 = 첫 문단 블록 앞 200자 (편집기 글은 태그를 뺀 보이는 글, #136)
		p.description = sections.stream().filter(s -> "text".equals(s.kind())).findFirst()
				.map(s -> RichText.preview(s.body(), 200)).orElse("");
	}

	/** positions(여러 개) — 빠지면 예전 화면처럼 position 하나. "all" · 빈 값은 버리고, 순서는 보낸 대로 */
	private static List<String> positions(PostingForm f, String label) {
		if (f.positions() == null) {
			return List.of(need(choice(f.position(), label + "(position)"), 30, "position"));
		}
		List<String> out = new ArrayList<>();
		for (String v : f.positions()) {
			String t = max(v, 30, "positions");
			if (t != null && !"all".equals(t) && !out.contains(t)) {
				out.add(t);
			}
		}
		if (out.isEmpty()) {
			throw invalid(label + "(positions) 을 하나 이상 선택하세요");
		}
		if (out.size() > MAX_POSITIONS) {
			throw invalid(label + "(positions) 는 " + MAX_POSITIONS + "개까지입니다");
		}
		return List.copyOf(out);
	}

	/** always 거나 비었으면 상시모집. 마감일 자정 = 다음 날 0시(올린 사람 시간대) → closes_at */
	private void deadline(PostingData p, PostingForm f, UUID userId, PostingData before) {
		String d = strip(f.deadline());
		if (Boolean.TRUE.equals(f.always()) || d == null) {
			p.deadline = null;
			p.deadlineTz = null;
			p.closesAt = null;
			return;
		}
		LocalDate date;
		try {
			date = LocalDate.parse(d);
		}
		catch (DateTimeParseException e) {
			throw invalid("마감일(deadline)은 2026-10-31 형식입니다");
		}
		if (before != null && date.equals(before.deadline)) {
			return; // 그대로 — 이미 지났어도 다른 항목은 고칠 수 있게
		}
		String tz = postings.userTimezone(userId);
		Instant closesAt = date.plusDays(1).atStartOfDay(ZoneId.of(tz)).toInstant();
		if (!closesAt.isAfter(Instant.now())) {
			throw deadlinePassed();
		}
		p.deadline = date;
		p.deadlineTz = tz;
		p.closesAt = closesAt;
	}

	/** 폼 블록 → 저장할 섹션. 화면처럼 제목 · 내용이 빈 블록은 버림. 이미지는 내가 POSTING_IMAGE 로 올린 것만 */
	private List<PostingSection> sections(List<Block> blocks, UUID userId, List<PostingSection> before) {
		if (blocks == null) {
			return List.of();
		}
		if (blocks.size() > MAX_BLOCKS) {
			throw invalid("상세 설명 블록은 " + MAX_BLOCKS + "개까지입니다");
		}
		var out = new ArrayList<PostingSection>();
		for (Block b : blocks) {
			if (b == null) {
				continue;
			}
			String heading = max(b.heading(), 100, "blocks.heading");
			String kind = b.kind() != null ? b.kind() : b.imageUrl() != null ? "image" : b.items() != null ? "list" : "text";
			switch (kind) {
				case "text" -> {
					// 편집기 HTML 은 허용 태그만 남기고, 5000자는 보이는 글자로 셈 (#136)
					String body = RichText.clean(b.body(), 5000, "blocks.body");
					if (heading != null && body != null) {
						out.add(new PostingSection(heading, kind, null, body, null, null));
					}
				}
				case "list" -> {
					List<String> items = b.items() == null ? List.of()
							: b.items().stream().map(PostingForms::strip).filter(Objects::nonNull).toList();
					if (items.size() > MAX_ITEMS) {
						throw invalid("blocks.items 는 " + MAX_ITEMS + "개까지입니다");
					}
					items.forEach(i -> max(i, 300, "blocks.items"));
					if (heading != null && !items.isEmpty()) {
						out.add(new PostingSection(heading, kind, items, null, null, null));
					}
				}
				case "image" -> {
					String url = max(b.imageUrl(), 500, "blocks.imageUrl");
					String caption = max(b.caption(), 200, "blocks.caption");
					if (heading != null && url != null) {
						boolean kept = before.stream().anyMatch(s -> url.equals(s.imageUrl()));
						if (!kept) {
							checkUpload(url, userId);
						}
						out.add(new PostingSection(heading, kind, null, null, url, caption));
					}
				}
				default -> throw invalid("blocks.kind 는 text · list · image 중 하나입니다");
			}
		}
		return out;
	}

	private void checkUpload(String url, UUID userId) {
		String prefix = storage.publicUrl("");
		boolean ok = url.startsWith(prefix)
				&& postings.ownsUpload(userId, "POSTING_IMAGE", url.substring(prefix.length()));
		if (!ok) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD", "직접 올린 이미지만 쓸 수 있습니다");
		}
	}

	List<PostingSection> sections(String sectionsJson) {
		return List.of(json.readValue(sectionsJson, PostingSection[].class));
	}

	static String game(String v) {
		return Game.parse(v).orElseThrow(() -> invalid("게임(game)을 확인해 주세요")).name();
	}

	static String region(String v) {
		return Region.parse(v).orElseThrow(() -> invalid("지역(region)을 확인해 주세요")).name();
	}

	static String level(String v) {
		if (!"PRO".equals(v) && !"AMATEUR".equals(v)) {
			throw invalid("레벨(level)은 PRO · AMATEUR 중 하나입니다");
		}
		return v;
	}

	static PostingKind kind(String v) {
		PostingKind k = Enums.of(PostingKind.class, v);
		if (k == null) {
			throw invalid("공고 종류(kind)는 PLAYER · STAFF 중 하나입니다");
		}
		return k;
	}

	/** 고르는 칸: 비었거나 "all" 이면 400 */
	private static String choice(String v, String name) {
		String t = strip(v);
		if (t == null || "all".equals(t)) {
			throw invalid(name + " 을 선택하세요");
		}
		return t;
	}

	private static String need(String v, int maxLength, String name) {
		String t = max(v, maxLength, name);
		if (t == null) {
			throw invalid(name + " 을 입력해 주세요");
		}
		return t;
	}

	/** 앞뒤 공백 자르고 빈 값은 null. 길이 넘으면 400 */
	private static String max(String v, int maxLength, String name) {
		String t = strip(v);
		if (t != null && t.length() > maxLength) {
			throw invalid(name + " 는 " + maxLength + "자까지입니다");
		}
		return t;
	}

	private static String strip(String v) {
		if (v == null) {
			return null;
		}
		String t = v.strip();
		return t.isEmpty() ? null : t;
	}

	private static ApiException notOrg() {
		return new ApiException(HttpStatus.FORBIDDEN, "NOT_ORG", "구단 계정만 공고를 올릴 수 있습니다");
	}

	static ApiException deadlinePassed() {
		return new ApiException(HttpStatus.BAD_REQUEST, "DEADLINE_PASSED", "마감일이 이미 지났습니다. 마감일을 바꿔 주세요");
	}

}
