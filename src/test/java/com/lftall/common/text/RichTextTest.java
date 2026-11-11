package com.lftall.common.text;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.lftall.common.error.ApiException;

/** 글 편집기 HTML 정리 (#136) — 스프링 · DB 없이 도는 단위 테스트 */
class RichTextTest {

	@Test
	void 허용한_태그는_남고_위험한_태그는_지워진다() {
		String out = RichText.clean("<p><strong>굵게</strong><script>alert(1)</script></p>", 100, "body");
		assertThat(out).isEqualTo("<p><strong>굵게</strong></p>");
	}

	@Test
	void 이벤트_속성_style_은_지워진다() {
		String out = RichText.clean("<p onclick=\"x()\" style=\"color:red\"><em>a</em><u>b</u><s>c</s></p>", 100, "body");
		assertThat(out).isEqualTo("<p><em>a</em><u>b</u><s>c</s></p>");
	}

	@Test
	void 링크는_http_https_만_남고_rel_target_은_서버가_붙인다() {
		String out = RichText.clean("<p><a href=\"javascript:alert(1)\">x</a> <a href=\"https://lftall.com\" rel=\"opener\">y</a></p>",
				100, "body");
		assertThat(out).doesNotContain("javascript");
		assertThat(out).contains("<a href=\"https://lftall.com\"");
		assertThat(out).contains("rel=\"noopener noreferrer nofollow ugc\"");
		assertThat(out).contains("target=\"_blank\"");
	}

	@Test
	void 글자색은_정해_둔_값만_남는다() {
		String out = RichText.clean("<p><span data-color=\"red\">빨강</span><span data-color=\"#f00\">이상한색</span></p>", 100, "body");
		assertThat(out).isEqualTo("<p><span data-color=\"red\">빨강</span>이상한색</p>");
	}

	@Test
	void 목록_소제목_줄바꿈은_남는다() {
		String in = "<h3>제목</h3><ul><li><p>하나</p></li></ul><ol><li><p>둘</p></li></ol><p>a<br>b</p>";
		assertThat(RichText.clean(in, 100, "body")).isEqualTo(in);
		assertThat(RichText.text(in)).isEqualTo("제목\n하나\n둘\na\nb");
	}

	@Test
	void 평문은_그대로_둔다() {
		String in = "첫 줄\n둘째 줄 <3 <b>태그 아님</b>";
		assertThat(RichText.clean(in, 100, "body")).isEqualTo(in);
	}

	@Test
	void 글자_수는_보이는_글자로_센다() {
		String five = "<p><strong><span data-color=\"blue\">가나다라마</span></strong></p>";
		assertThat(RichText.clean(five, 5, "body")).isEqualTo(five);
		assertThatThrownBy(() -> RichText.clean("<p>가나다라마바</p>", 5, "body"))
				.isInstanceOf(ApiException.class)
				.hasMessageContaining("5자까지");
	}

	@Test
	void 빈_문단만_있으면_null() {
		assertThat(RichText.clean("<p></p><p> </p>", 100, "body")).isNull();
		assertThat(RichText.clean("   ", 100, "body")).isNull();
	}

	@Test
	void 이어_붙인_글도_태그를_뺀다() {
		assertThat(RichText.plain("제목\n<p><strong>굵게</strong></p><ul><li><p>항목</p></li></ul>")).isEqualTo("제목\n굵게\n항목");
		assertThat(RichText.plain("그냥 <3 글")).isEqualTo("그냥 <3 글");
	}

	@Test
	void 미리보기는_태그를_뺀_앞글자() {
		assertThat(RichText.preview("<p><strong>가나다</strong>라마</p><p>바사</p>", 4)).isEqualTo("가나다라");
	}
}
