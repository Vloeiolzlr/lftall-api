package com.lftall.auth;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

/**
 * 회원 비밀번호 규칙 (7-11, #69): 8~72자 + 영문 · 숫자 · 특수문자 모두.
 * 가입 · 비밀번호 재설정에 같이 씀. 틀리면 400 VALIDATION_FAILED (fields.password).
 * 72자 = bcrypt 가 읽는 최대 길이. null 은 통과 (@NotBlank 가 따로 막음)
 */
@Documented
@Constraint(validatedBy = Password.Validator.class)
@Target({ ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT })
@Retention(RetentionPolicy.RUNTIME)
public @interface Password {

	String message() default "비밀번호는 8~72자, 영문 · 숫자 · 특수문자를 모두 넣어 주세요";

	Class<?>[] groups() default {};

	Class<? extends Payload>[] payload() default {};

	class Validator implements ConstraintValidator<Password, String> {

		@Override
		public boolean isValid(String value, ConstraintValidatorContext context) {
			return value == null || valid(value);
		}

		private static boolean valid(String pw) {
			if (pw.length() < 8 || pw.length() > 72) {
				return false;
			}
			boolean letter = false, digit = false, special = false;
			for (char c : pw.toCharArray()) {
				if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
					letter = true;
				}
				else if (c >= '0' && c <= '9') {
					digit = true;
				}
				else if (!Character.isWhitespace(c) && !Character.isLetterOrDigit(c)) {
					special = true; // !@#$%^&* 같은 기호 (한글 · 공백은 특수문자로 안 침)
				}
			}
			return letter && digit && special;
		}

	}

}
