package com.lftall.translate;

import java.util.Map;

/**
 * 한국어 → 영어 번역기 (#199). 엔진은 갈아 끼울 수 있게 인터페이스로 둠 (지금은 Claude Haiku 5.5).
 * <p>
 * 칸 이름 → 원문을 받아 칸 이름 → 번역문을 돌려줌. 리치 텍스트 HTML 은 태그를 그대로 둔 채 글자만 번역.
 * 이미 영어인 칸은 그대로 돌려줌.
 */
public interface Translator {

	/** 번역 결과. inputTokens · outputTokens 는 비용 계산용 (엔진이 모르면 0) */
	record Result(Map<String, String> texts, String model, long inputTokens, long outputTokens) {
	}

	/** 번역 실패 (네트워크 · 거절 · 형식 오류). retry = 나중에 다시 해 볼 만한지 */
	class TranslateException extends RuntimeException {

		private final boolean retry;

		public TranslateException(String message, boolean retry, Throwable cause) {
			super(message, cause);
			this.retry = retry;
		}

		public boolean retry() {
			return retry;
		}

	}

	/** 키가 있어 실제로 번역할 수 있는지 (없으면 번역 기능 전체가 꺼짐) */
	boolean enabled();

	/** 이 엔진이 쓰는 모델 이름 (content_translations.model) */
	String model();

	/** 100만 토큰당 값 (달러). 월 상한 계산용 */
	double inputPricePerMTok();

	double outputPricePerMTok();

	Result translate(Map<String, String> fields);

}
