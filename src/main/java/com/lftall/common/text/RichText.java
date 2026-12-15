package com.lftall.common.text;

import java.util.Set;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.safety.Safelist;
import org.jsoup.select.NodeVisitor;
import org.springframework.http.HttpStatus;

import com.lftall.common.error.ApiException;

/**
 * 글 편집기(웹 Tiptap)로 쓴 글 (#136).
 * <p>
 * 편집기 글은 &lt;p&gt; · &lt;h3&gt; · &lt;ul&gt; · &lt;ol&gt; 로 시작하는 HTML 이고, 그 밖의 글은 예전 평문으로 보고 그대로 둡니다.
 * HTML 은 허용한 태그 · 속성만 남기고 나머지(script, style, onclick, javascript: 링크 등)는 지웁니다.
 * 글자 수 제한은 태그를 뺀 <b>보이는 글자 수</b>로 셉니다.
 */
public final class RichText {

	/** 글자색 — 웹에서 data-color 값으로 테마에 맞는 색을 칠합니다. 이 밖의 값은 지웁니다 */
	public static final Set<String> COLORS = Set.of("red", "orange", "green", "blue", "purple");

	/** 링크에 서버가 붙이는 값 (남이 쓴 글이라 nofollow · ugc) */
	private static final String LINK_REL = "noopener noreferrer nofollow ugc";

	/** 태그 포함 전체 길이 상한 = 보이는 글자 제한 × 이 배수 + 여유 (서식이 많아도 넉넉하게) */
	private static final int HTML_FACTOR = 8;
	private static final int HTML_SLACK = 2000;

	private static final Pattern HTML_START = Pattern.compile("^\\s*<(p|h3|ul|ol)[\\s>]", Pattern.CASE_INSENSITIVE);

	/** 글 중간 어디든 편집기 블록 태그가 있는지 (여러 글을 이어 붙인 경우) */
	private static final Pattern HTML_ANY = Pattern.compile("<(p|h3|ul|ol)[\\s>]", Pattern.CASE_INSENSITIVE);

	private static final Safelist SAFE = new Safelist()
			.addTags("p", "br", "strong", "em", "u", "s", "h3", "ul", "ol", "li", "a", "span")
			.addAttributes("a", "href")
			.addProtocols("a", "href", "http", "https")
			.addEnforcedAttribute("a", "rel", LINK_REL)
			.addEnforcedAttribute("a", "target", "_blank")
			.addAttributes("span", "data-color");

	private static final Document.OutputSettings OUT = new Document.OutputSettings().prettyPrint(false);

	private RichText() {
	}

	/** 편집기 HTML 인지 (아니면 평문) */
	public static boolean isHtml(String v) {
		return v != null && HTML_START.matcher(v).find();
	}

	/**
	 * 저장 전 정리: 앞뒤 공백 자르고 빈 값은 null, HTML 이면 허용 태그만 남김.
	 * 보이는 글자가 maxLength 를 넘거나 HTML 이 너무 길면 400.
	 */
	public static String clean(String v, int maxLength, String name) {
		if (v == null || v.isBlank()) {
			return null;
		}
		String t = v.strip();
		if (isHtml(t)) {
			if (t.length() > maxLength * HTML_FACTOR + HTML_SLACK) {
				throw tooLong(name, maxLength);
			}
			t = sanitize(t);
		}
		String text = text(t);
		if (text.isBlank()) {
			return null;
		}
		if (text.length() > maxLength) {
			throw tooLong(name, maxLength);
		}
		return t;
	}

	/** 태그를 뺀 보이는 글 (문단 · 소제목 · 목록 항목 · 줄바꿈 사이는 줄바꿈 하나). 평문은 그대로 */
	public static String text(String v) {
		if (v == null) {
			return "";
		}
		return isHtml(v) ? visible(v) : v.strip();
	}

	/**
	 * 평문과 편집기 HTML 이 섞여 이어 붙은 글에서 태그를 뺀 글 (신고 사본 · 자동 검사처럼 여러 칸을 합친 곳).
	 * 편집기 블록 태그가 없으면 그대로.
	 */
	public static String plain(String v) {
		if (v == null) {
			return "";
		}
		return HTML_ANY.matcher(v).find() ? visible(v) : v.strip();
	}

	private static String visible(String v) {
		var sb = new StringBuilder();
		Jsoup.parseBodyFragment(v).body().traverse(new NodeVisitor() {
			@Override
			public void head(Node node, int depth) {
				if (node instanceof TextNode tn) {
					sb.append(tn.getWholeText());
				} else if (node instanceof Element e && "br".equals(e.normalName())) {
					sb.append('\n');
				}
			}

			@Override
			public void tail(Node node, int depth) {
				if (node instanceof Element e && Set.of("p", "h3", "li").contains(e.normalName())
						&& !sb.isEmpty() && sb.charAt(sb.length() - 1) != '\n') {
					sb.append('\n');
				}
			}
		});
		return sb.toString().strip();
	}

	/** 앞 n 글자 (보이는 글 기준). 목록 카드 설명 같은 곳 */
	public static String preview(String v, int n) {
		String t = text(v);
		return t.length() > n ? t.substring(0, n) : t;
	}

	/**
	 * 바깥에서 받은 HTML(AI 번역 결과 #199)을 저장 전과 같은 규칙으로 정리. 길이 검사는 안 함.
	 * 편집기 HTML 이 아니면(평문) 그대로 돌려줌.
	 */
	public static String safe(String v) {
		return v == null || !isHtml(v) ? v : sanitize(v.strip());
	}

	private static String sanitize(String html) {
		Document doc = Jsoup.parseBodyFragment(Jsoup.clean(html, "", SAFE, OUT));
		doc.outputSettings(OUT);
		for (Element span : doc.body().select("span")) {
			String c = span.attr("data-color");
			if (!COLORS.contains(c)) {
				span.unwrap(); // 색 없는 span 은 감싼 것만 벗김
			}
		}
		return doc.body().html();
	}

	private static ApiException tooLong(String name, int maxLength) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", name + " 는 " + maxLength + "자까지입니다");
	}
}
