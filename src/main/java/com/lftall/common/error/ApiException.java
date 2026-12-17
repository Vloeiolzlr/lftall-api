package com.lftall.common.error;

import org.springframework.http.HttpStatus;

/**
 * 서비스 코드에서 던지는 예외. GlobalExceptionHandler 가 { code, message } 로 바꿔 내려줍니다.
 * 예) throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "이미 가입된 이메일입니다");
 */
public class ApiException extends RuntimeException {

	private final HttpStatus status;
	private final String code;

	public ApiException(HttpStatus status, String code, String message) {
		super(message);
		this.status = status;
		this.code = code;
	}

	public HttpStatus status() {
		return status;
	}

	public String code() {
		return code;
	}

	// 자주 쓰는 것
	public static ApiException unauthorized() {
		return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "로그인이 필요합니다");
	}

	public static ApiException forbidden() {
		return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "권한이 없습니다");
	}

	/** 400 VALIDATION_FAILED — 입력값이 규칙에 안 맞음. message 는 화면에 그대로 보여도 되는 문구 (#209) */
	public static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

	/** 403 NOT_PLAYER — 선수 계정만 쓰는 기능 (#223) */
	public static ApiException notPlayer() {
		return new ApiException(HttpStatus.FORBIDDEN, "NOT_PLAYER", "선수 계정만 쓸 수 있습니다");
	}

	public static ApiException notFound() {
		return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "찾을 수 없습니다");
	}

}
