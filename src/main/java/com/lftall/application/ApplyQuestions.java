package com.lftall.application;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lftall.common.error.ApiException;
import com.lftall.common.text.RichText;

/**
 * 지원서 질문 · 답 (2026-10-21 결정, #102) — 구글 폼 대신 공고마다 구단이 질문을 만듦
 * - 질문 종류: SHORT(짧은 답) · LONG(긴 글) · CHOICE(하나 고르기) · MULTI(여러 개 고르기) · DATE(날짜) · FILE(이미지 파일)
 * - 공고 하나에 최대 30개. 제목 100자 · 설명 300자 · 선택지 20개(각 100자) · 파일 1~5개
 * - 휴대폰 번호는 받지 않음: 질문에 휴대폰 · 전화번호가 들어가거나 답에 휴대폰 번호를 쓰면 400 PHONE_NOT_ALLOWED
 * - 답은 질문 글 사본과 함께 저장 → 나중에 구단이 질문을 바꿔도 이미 낸 답은 그대로 읽힘
 * - 조건부 필수("~인 사람만")는 1차에 없음 — 설명 글로 안내하고 선택 질문으로
 */
public final class ApplyQuestions {

	private ApplyQuestions() {
	}

	public static final int MAX_QUESTIONS = 30;
	private static final int MAX_OPTIONS = 20;
	private static final int MAX_FILES = 5;
	private static final int MAX_SHORT = 300;
	private static final int MAX_LONG = 3000;
	private static final int MAX_OTHER = 100;
	private static final Set<String> TYPES = Set.of("SHORT", "LONG", "CHOICE", "MULTI", "DATE", "FILE");
	private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,40}");
	/** 휴대폰 번호를 묻는 질문 */
	private static final Pattern PHONE_QUESTION = Pattern.compile(
			"(?i)(휴대\\s*폰|핸드\\s*폰|휴대\\s*전화|전화\\s*번호|폰\\s*번호|연락처\\s*번호|phone|010)");
	/** 답에 쓴 휴대폰 번호 (010-1234-5678 · 01012345678 등) */
	private static final Pattern PHONE_NUMBER = Pattern.compile("01[016789][-\\s.]?\\d{3,4}[-\\s.]?\\d{4}");

	/**
	 * 질문 하나. 공고 등록 · 수정 요청과 상세 응답에 같은 모양.
	 * required 는 응답에 항상 있음. options · allowOther 는 CHOICE · MULTI 만, maxFiles 는 FILE 만
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Question(String id, String type, String title, String help, Boolean required, List<String> options,
			Boolean allowOther, Integer maxFiles) {
	}

	/**
	 * 지원할 때 낸 답 하나 (요청). SHORT · LONG · DATE · CHOICE 는 value,
	 * MULTI 는 values (고른 선택지), FILE 은 values (올린 지원서 파일 주소). 기타 칸 답은 선택지에 없는 글로
	 */
	public record Answer(String questionId, String value, List<String> values) {
	}

	/** 저장 · 응답하는 답 = 답 + 그때 질문 종류 · 제목 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record StoredAnswer(String questionId, String type, String title, String value, List<String> values) {
	}

	/** 공고 폼의 질문 → 저장할 질문. 빈 id 는 새로 만듦 */
	public static List<Question> questions(List<Question> in) {
		if (in == null) {
			return List.of();
		}
		if (in.size() > MAX_QUESTIONS) {
			throw invalid("지원서 질문은 " + MAX_QUESTIONS + "개까지입니다");
		}
		var out = new ArrayList<Question>();
		var ids = new HashSet<String>();
		for (Question q : in) {
			if (q == null) {
				continue;
			}
			String id = strip(q.id());
			if (id == null) {
				id = "q" + UUID.randomUUID().toString().substring(0, 8);
			}
			if (!ID.matcher(id).matches() || !ids.add(id)) {
				throw invalid("질문 id 를 확인해 주세요");
			}
			String type = strip(q.type());
			if (type == null || !TYPES.contains(type)) {
				throw invalid("질문 종류(type)는 SHORT · LONG · CHOICE · MULTI · DATE · FILE 중 하나입니다");
			}
			String title = max(q.title(), 100, "질문 제목");
			if (title == null) {
				throw invalid("질문 제목을 입력해 주세요");
			}
			// 편집기 HTML 은 허용 태그만 남기고, 300자는 보이는 글자로 셈 (#136)
			String help = RichText.clean(q.help(), 300, "질문 설명");
			boolean choice = "CHOICE".equals(type) || "MULTI".equals(type);
			List<String> options = null;
			if (choice) {
				options = q.options() == null ? List.of()
						: q.options().stream().map(ApplyQuestions::strip).filter(Objects::nonNull).distinct().toList();
				if (options.isEmpty() || options.size() > MAX_OPTIONS) {
					throw invalid("'" + title + "' 질문의 선택지는 1~" + MAX_OPTIONS + "개입니다");
				}
				options.forEach(o -> max(o, 100, "선택지"));
			}
			Integer maxFiles = null;
			if ("FILE".equals(type)) {
				maxFiles = q.maxFiles() == null ? 1 : q.maxFiles();
				if (maxFiles < 1 || maxFiles > MAX_FILES) {
					throw invalid("'" + title + "' 질문의 파일 개수는 1~" + MAX_FILES + "개입니다");
				}
			}
			String all = title + " " + RichText.text(help) + " " + (options == null ? "" : String.join(" ", options));
			if (PHONE_QUESTION.matcher(all).find()) {
				throw new ApiException(HttpStatus.BAD_REQUEST, "PHONE_NOT_ALLOWED",
						"휴대폰 번호는 지원서로 받을 수 없어요. 연락은 디스코드나 이메일로 해 주세요");
			}
			out.add(new Question(id, type, title, help, Boolean.TRUE.equals(q.required()), options,
					choice ? Boolean.TRUE.equals(q.allowOther()) : null, maxFiles));
		}
		return out;
	}

	/**
	 * 낸 답 검사 → 저장할 답 (질문 순서, 답 안 한 선택 질문은 빠짐).
	 * 공고에 없는 질문에 답했으면 409 QUESTIONS_CHANGED (지원서를 쓰는 사이 구단이 질문을 바꿈).
	 * ownFile = 이 지원자가 올린 지원서 파일 주소인가
	 */
	public static List<StoredAnswer> answers(List<Question> questions, List<Answer> in, Predicate<String> ownFile) {
		Map<String, Answer> byId = new HashMap<>();
		for (Answer a : in == null ? List.<Answer>of() : in) {
			if (a == null) {
				continue;
			}
			if (a.questionId() == null || byId.put(a.questionId(), a) != null) {
				throw invalid("답의 questionId 를 확인해 주세요");
			}
		}
		Set<String> known = new HashSet<>();
		questions.forEach(q -> known.add(q.id()));
		if (!known.containsAll(byId.keySet())) {
			throw new ApiException(HttpStatus.CONFLICT, "QUESTIONS_CHANGED", "공고 질문이 바뀌었어요. 새로고침한 뒤 다시 써 주세요");
		}
		var out = new ArrayList<StoredAnswer>();
		for (Question q : questions) {
			StoredAnswer s = answer(q, byId.get(q.id()), ownFile);
			if (s == null) {
				if (Boolean.TRUE.equals(q.required())) {
					throw new ApiException(HttpStatus.BAD_REQUEST, "ANSWER_REQUIRED", "'" + q.title() + "' 질문에 답해 주세요");
				}
				continue;
			}
			out.add(s);
		}
		return out;
	}

	/** 질문 하나의 답. 안 했으면 null */
	private static StoredAnswer answer(Question q, Answer a, Predicate<String> ownFile) {
		if (a == null) {
			return null;
		}
		String name = "'" + q.title() + "' 답";
		switch (q.type()) {
			case "SHORT", "LONG" -> {
				String v = max(a.value(), "SHORT".equals(q.type()) ? MAX_SHORT : MAX_LONG, name);
				return v == null ? null : text(q, noPhone(v), null);
			}
			case "DATE" -> {
				String v = strip(a.value());
				if (v == null) {
					return null;
				}
				try {
					LocalDate d = LocalDate.parse(v);
					if (d.getYear() < 1900 || d.getYear() > 2100) {
						throw new DateTimeParseException("range", v, 0);
					}
				}
				catch (DateTimeParseException e) {
					throw invalid(name + "은 2026-10-31 형식의 날짜입니다");
				}
				return text(q, v, null);
			}
			case "CHOICE" -> {
				String v = max(a.value(), MAX_OTHER, name);
				if (v == null) {
					return null;
				}
				if (!q.options().contains(v) && !Boolean.TRUE.equals(q.allowOther())) {
					throw invalid(name + "은 선택지 중 하나입니다");
				}
				return text(q, noPhone(v), null);
			}
			case "MULTI" -> {
				List<String> vs = list(a.values());
				if (vs.isEmpty()) {
					return null;
				}
				long others = vs.stream().filter(v -> !q.options().contains(v)).count();
				if (others > (Boolean.TRUE.equals(q.allowOther()) ? 1 : 0)) {
					throw invalid(name + "은 선택지 중에서 골라 주세요");
				}
				vs.forEach(v -> noPhone(max(v, MAX_OTHER, name)));
				return text(q, null, vs);
			}
			case "FILE" -> {
				List<String> vs = list(a.values());
				if (vs.isEmpty()) {
					return null;
				}
				if (vs.size() > q.maxFiles()) {
					throw invalid(name + " 파일은 " + q.maxFiles() + "개까지입니다");
				}
				if (!vs.stream().allMatch(ownFile)) {
					throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD", "직접 올린 파일만 낼 수 있습니다");
				}
				return text(q, null, vs);
			}
			default -> throw new IllegalStateException(q.type());
		}
	}

	private static StoredAnswer text(Question q, String value, List<String> values) {
		return new StoredAnswer(q.id(), q.type(), q.title(), value, values);
	}

	private static List<String> list(List<String> in) {
		return in == null ? List.of()
				: in.stream().map(ApplyQuestions::strip).filter(Objects::nonNull).distinct().toList();
	}

	private static String noPhone(String v) {
		if (PHONE_NUMBER.matcher(v).find()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "PHONE_NOT_ALLOWED",
					"지원서에 휴대폰 번호는 쓰지 말아 주세요. 연락은 디스코드나 이메일로 해요");
		}
		return v;
	}

	private static String max(String v, int maxLength, String name) {
		String t = strip(v);
		if (t != null && t.length() > maxLength) {
			throw invalid(name + "은 " + maxLength + "자까지입니다");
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

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
