package com.lftall.common.error;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.servlet.HandlerMapping;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lftall.auth.SessionService.AuthSession;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 컨트롤러에서 난 에러를 모두 { code, message } 로 통일합니다 (프론트 ApiError 가 code 로 분기).
 * 검증 실패만 400 + fields.
 * ※ Security 필터에서 난 401 · 404 는 여기까지 안 옵니다 → 다음 조각 SecurityConfig 에서 같은 모양으로 씀.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	private final ErrorAlerter alerter;

	public GlobalExceptionHandler(ErrorAlerter alerter) {
		this.alerter = alerter;
	}

	/** 에러 응답 바디. fields 는 검증 실패일 때만 들어감 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ErrorBody(String code, String message, Map<String, String> fields) {
		public ErrorBody(String code, String message) {
			this(code, message, null);
		}
	}

	@ExceptionHandler(ApiException.class)
	ResponseEntity<ErrorBody> api(ApiException e) {
		return ResponseEntity.status(e.status()).body(new ErrorBody(e.code(), e.getMessage()));
	}

	// @Valid 실패 → { code, message, fields: { email: "...", password: "..." } }
	@ExceptionHandler(MethodArgumentNotValidException.class)
	ResponseEntity<ErrorBody> invalid(MethodArgumentNotValidException e) {
		Map<String, String> fields = new LinkedHashMap<>();
		e.getBindingResult().getFieldErrors()
				.forEach(f -> fields.putIfAbsent(f.getField(), f.getDefaultMessage()));
		return ResponseEntity.badRequest()
				.body(new ErrorBody("VALIDATION_FAILED", "입력값을 확인해 주세요", fields));
	}

	// JSON 문법 오류 · 경로/쿼리 값 타입이 안 맞음
	@ExceptionHandler({ HttpMessageNotReadableException.class, TypeMismatchException.class })
	ResponseEntity<ErrorBody> badRequest(Exception e) {
		return ResponseEntity.badRequest().body(new ErrorBody("BAD_REQUEST", "요청 형식이 올바르지 않습니다"));
	}

	// 업로드: 전체 상한(application.yaml multipart 10MB)을 넘음 · multipart 가 아님
	@ExceptionHandler(MaxUploadSizeExceededException.class)
	ResponseEntity<ErrorBody> tooLarge(MaxUploadSizeExceededException e) {
		return ResponseEntity.badRequest().body(new ErrorBody("FILE_TOO_LARGE", "파일은 10MB 까지 올릴 수 있습니다"));
	}

	@ExceptionHandler(MultipartException.class)
	ResponseEntity<ErrorBody> multipart(MultipartException e) {
		return ResponseEntity.badRequest().body(new ErrorBody("BAD_REQUEST", "요청 형식이 올바르지 않습니다"));
	}

	// @PreAuthorize 실패 · 로그인 안 됨 → 여기서 잡지 않고 Security 로 돌려보냄 (관리자 API 404 처리를 거기서 함)
	@ExceptionHandler({ AccessDeniedException.class, AuthenticationException.class })
	void security(RuntimeException e) {
		throw e;
	}

	// 나머지. Spring 표준 에러(없는 주소 404 · 메서드 405 · 파라미터 빠짐 400 …)는 그 상태 그대로,
	// 그 밖의 에러는 500 — 원인은 로그 · #api-에러 디스코드 채널에만 (#158), 응답엔 숨김
	@ExceptionHandler(Exception.class)
	ResponseEntity<ErrorBody> other(Exception e, HttpServletRequest req) {
		HttpStatusCode status = (e instanceof ErrorResponse r) ? r.getStatusCode() : HttpStatusCode.valueOf(500);
		if (status.is5xxServerError()) {
			log.error("처리하지 못한 에러", e);
			// 주소는 쿼리 빼고, 묶는 기준은 /api/players/{id} 처럼 id 를 뺀 모양
			Object pattern = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
			alerter.api(e, req.getMethod() + " " + req.getRequestURI(),
					pattern == null ? null : req.getMethod() + " " + pattern, userId());
		}
		return ResponseEntity.status(status).body(new ErrorBody(code(status), message(status)));
	}

	/** 로그인한 회원 id (없으면 null) */
	private static UUID userId() {
		Authentication auth = SecurityContextHolder.getContext().getAuthentication();
		return auth != null && auth.getPrincipal() instanceof AuthSession s ? s.userId() : null;
	}

	private static String code(HttpStatusCode status) {
		return switch (status.value()) {
			case 404 -> "NOT_FOUND";
			case 405 -> "METHOD_NOT_ALLOWED";
			case 413 -> "PAYLOAD_TOO_LARGE";
			case 415 -> "UNSUPPORTED_MEDIA_TYPE";
			default -> status.is4xxClientError() ? "BAD_REQUEST" : "INTERNAL_ERROR";
		};
	}

	private static String message(HttpStatusCode status) {
		return switch (status.value()) {
			case 404 -> "찾을 수 없습니다";
			case 405 -> "지원하지 않는 요청입니다";
			default -> status.is4xxClientError() ? "요청 형식이 올바르지 않습니다" : "잠시 후 다시 시도해 주세요";
		};
	}

}
