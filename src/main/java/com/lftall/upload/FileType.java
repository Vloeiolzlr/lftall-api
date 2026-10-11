package com.lftall.upload;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * 받는 파일 형식. 확장자 · Content-Type 은 믿지 않고 파일 앞부분(매직 바이트)으로 판단합니다.
 * 이미지는 가로 · 세로도 머리 부분에서 읽습니다 (클랜 홍보 이미지 원본 비율 저장 · 깨진 이미지 거르기).
 */
public enum FileType {

	PNG("image/png", "png"),
	JPEG("image/jpeg", "jpg"),
	WEBP("image/webp", "webp"),
	PDF("application/pdf", "pdf");

	public static final Set<FileType> IMAGES = EnumSet.of(PNG, JPEG, WEBP);
	public static final Set<FileType> DOCS = EnumSet.of(PDF, PNG, JPEG, WEBP);

	private final String contentType;
	private final String ext;

	FileType(String contentType, String ext) {
		this.contentType = contentType;
		this.ext = ext;
	}

	public String contentType() {
		return contentType;
	}

	public String ext() {
		return ext;
	}

	public boolean isImage() {
		return this != PDF;
	}

	/** 가로 · 세로 (픽셀) */
	public record Size(int width, int height) {
	}

	/** 앞부분으로 형식 판단. 모르는 형식(GIF 등)이면 empty */
	public static Optional<FileType> detect(byte[] b) {
		if (startsWith(b, 0, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) {
			return Optional.of(PNG);
		}
		if (startsWith(b, 0, 0xFF, 0xD8, 0xFF)) {
			return Optional.of(JPEG);
		}
		if (startsWith(b, 0, 'R', 'I', 'F', 'F') && startsWith(b, 8, 'W', 'E', 'B', 'P')) {
			return Optional.of(WEBP);
		}
		if (startsWith(b, 0, '%', 'P', 'D', 'F', '-')) {
			return Optional.of(PDF);
		}
		return Optional.empty();
	}

	/** 이미지 가로 · 세로. 머리 부분이 깨졌으면 empty */
	public Optional<Size> imageSize(byte[] b) {
		try {
			Size s = switch (this) {
				case PNG -> pngSize(b);
				case JPEG -> jpegSize(b);
				case WEBP -> webpSize(b);
				case PDF -> null;
			};
			return Optional.ofNullable(s).filter(x -> x.width() > 0 && x.height() > 0);
		}
		catch (IndexOutOfBoundsException e) {
			return Optional.empty();
		}
	}

	// PNG: 16번째 바이트부터 IHDR 의 가로 · 세로 (4바이트씩, 빅엔디언)
	private static Size pngSize(byte[] b) {
		ByteBuffer buf = ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN);
		return new Size(buf.getInt(16), buf.getInt(20));
	}

	// JPEG: 마커를 따라가다 SOF(프레임 시작) 마커에서 세로 · 가로를 읽음
	private static Size jpegSize(byte[] b) {
		int i = 2;
		while (i + 9 < b.length) {
			if ((b[i] & 0xFF) != 0xFF) {
				return null;
			}
			int marker = b[i + 1] & 0xFF;
			if (marker == 0xFF) { // 채움 바이트
				i++;
				continue;
			}
			int len = u16be(b, i + 2);
			boolean sof = marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
			if (sof) {
				return new Size(u16be(b, i + 7), u16be(b, i + 5));
			}
			i += 2 + len;
		}
		return null;
	}

	// WEBP: 첫 청크 종류(VP8 · VP8L · VP8X)마다 위치가 다름
	private static Size webpSize(byte[] b) {
		if (startsWith(b, 12, 'V', 'P', '8', ' ')) { // 손실 압축
			return new Size(u16le(b, 26) & 0x3FFF, u16le(b, 28) & 0x3FFF);
		}
		if (startsWith(b, 12, 'V', 'P', '8', 'L')) { // 무손실
			int bits = ByteBuffer.wrap(b, 21, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
			return new Size((bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1);
		}
		if (startsWith(b, 12, 'V', 'P', '8', 'X')) { // 확장 (투명 · 애니메이션)
			return new Size(u24le(b, 24) + 1, u24le(b, 27) + 1);
		}
		return null;
	}

	private static boolean startsWith(byte[] b, int offset, int... sig) {
		if (b.length < offset + sig.length) {
			return false;
		}
		return Arrays.equals(Arrays.copyOfRange(b, offset, offset + sig.length),
				toBytes(sig));
	}

	private static byte[] toBytes(int[] sig) {
		byte[] out = new byte[sig.length];
		for (int i = 0; i < sig.length; i++) {
			out[i] = (byte) sig[i];
		}
		return out;
	}

	private static int u16be(byte[] b, int i) {
		return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
	}

	private static int u16le(byte[] b, int i) {
		return (b[i] & 0xFF) | ((b[i + 1] & 0xFF) << 8);
	}

	private static int u24le(byte[] b, int i) {
		return (b[i] & 0xFF) | ((b[i + 1] & 0xFF) << 8) | ((b[i + 2] & 0xFF) << 16);
	}

}
