package com.lftall.common;

import java.util.function.Consumer;

import jakarta.validation.valueextraction.ExtractedValue;
import jakarta.validation.valueextraction.ValueExtractor;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * PATCH 요청의 칸 하나 (#205). JSON 에서 세 가지를 구별함:
 * <ul>
 * <li>칸이 없음 → 요청 DTO 의 필드가 {@code null} (그대로 둠)</li>
 * <li>{@code "칸": null} → {@code Patch} 안의 값이 {@code null} (지움)</li>
 * <li>{@code "칸": 값} → {@code Patch} 안에 그 값 (바꿈)</li>
 * </ul>
 * {@code Optional} 을 필드로 쓰는 대신 이 타입을 씀 (Optional 은 반환값 전용으로 설계됨).
 * 안의 값 검사는 {@code Patch<@Size(max = 30) String>} 처럼 타입 인자에 붙이면 됨 ({@link Extractor}).
 */
@JsonDeserialize(using = Patch.Deserializer.class)
public final class Patch<T> {

	private static final Patch<?> NULL = new Patch<>(null);

	private final T value;

	private Patch(T value) {
		this.value = value;
	}

	@SuppressWarnings("unchecked")
	public static <T> Patch<T> of(T value) {
		return value == null ? (Patch<T>) NULL : new Patch<>(value);
	}

	/** 보낸 값. {@code null} = 지우라는 뜻 */
	public T value() {
		return value;
	}

	/** 칸을 보냈으면 (null 포함) apply 를 부름. 안 보냈으면 아무것도 안 함 */
	public static <T> void ifSent(Patch<T> patch, Consumer<T> apply) {
		if (patch != null) {
			apply.accept(patch.value);
		}
	}

	/** 칸을 보냈는지 */
	public static boolean sent(Patch<?> patch) {
		return patch != null;
	}

	@Override
	public String toString() {
		return "Patch[" + value + "]";
	}

	/** JSON → Patch. 안의 타입은 필드 선언({@code Patch<String>} 의 String)에서 꺼냄 */
	static final class Deserializer extends ValueDeserializer<Patch<?>> {

		private final JavaType valueType;

		Deserializer() {
			this(null);
		}

		private Deserializer(JavaType valueType) {
			this.valueType = valueType;
		}

		@Override
		public ValueDeserializer<?> createContextual(DeserializationContext ctxt, BeanProperty property) {
			JavaType type = property != null ? property.getType() : ctxt.getContextualType();
			JavaType inner = type == null ? null : type.containedType(0);
			return new Deserializer(inner == null ? ctxt.constructType(Object.class) : inner);
		}

		@Override
		public Patch<?> deserialize(JsonParser p, DeserializationContext ctxt) {
			// 숫자 · true/false 칸에 "812" 같은 글자가 오면 바꿔 주지 않고 400 (예전 Map 검사와 같게)
			if (p.currentToken() == JsonToken.VALUE_STRING && (valueType.isTypeOrSubTypeOf(Number.class)
					|| valueType.hasRawClass(Boolean.class))) {
				return ctxt.reportInputMismatch(this, "%s 칸에 글자를 보냈습니다", valueType.getRawClass().getSimpleName());
			}
			return Patch.of(ctxt.readValue(p, valueType));
		}

		/** "칸": null → 지움 */
		@Override
		public Object getNullValue(DeserializationContext ctxt) {
			return NULL;
		}

		/** 칸이 없음 → 필드 null (그대로 둠). 기본값은 getNullValue 라서 따로 막음 */
		@Override
		public Object getAbsentValue(DeserializationContext ctxt) {
			return null;
		}

	}

	/**
	 * Bean Validation 이 Patch 안의 값을 검사하게 해 줌 ({@code Patch<@Size(max = 30) String>}).
	 * META-INF/services/jakarta.validation.valueextraction.ValueExtractor 로 등록
	 */
	public static final class Extractor implements ValueExtractor<Patch<@ExtractedValue ?>> {

		@Override
		public void extractValues(Patch<?> originalValue, ValueReceiver receiver) {
			receiver.value(null, originalValue.value);
		}

	}

}
