package com.lftall.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.lftall.common.error.ApiException;

/** 직접 올린 파일 확인 (#227). 저장소는 가짜(mock)라 DB 없이 돎 */
class OwnedUploadsTest {

	private static final String FILES = "https://files.test/";
	private static final UUID ME = UUID.randomUUID();

	private UploadRepository uploads;
	private OwnedUploads owned;

	@BeforeEach
	void setUp() {
		uploads = mock(UploadRepository.class);
		FileStorage storage = mock(FileStorage.class);
		when(storage.publicUrl("")).thenReturn(FILES);
		owned = new OwnedUploads(uploads, storage);
	}

	@Test
	void 우리_주소이고_내가_그_용도로_올린_파일만() {
		when(uploads.ownsPublic(ME, UploadPurpose.ORG_LOGO, "org/a.png")).thenReturn(true);
		assertThat(owned.isOwnPublic(ME, UploadPurpose.ORG_LOGO, FILES + "org/a.png")).isTrue();
		assertThat(owned.isOwnPublic(ME, UploadPurpose.CLAN_LOGO, FILES + "org/a.png")).isFalse();
		assertThat(owned.isOwnPublic(UUID.randomUUID(), UploadPurpose.ORG_LOGO, FILES + "org/a.png")).isFalse();
	}

	@Test
	void 다른_사이트_주소나_null_은_DB_를_보지_않고_거절() {
		assertThat(owned.isOwnPublic(ME, UploadPurpose.AVATAR, "https://evil.test/a.png")).isFalse();
		assertThat(owned.isOwnPublic(ME, UploadPurpose.AVATAR, null)).isFalse();
		verify(uploads, never()).ownsPublic(any(), any(), anyString());
	}

	@Test
	void 아니면_400_INVALID_UPLOAD_와_보낸_문구() {
		assertThatThrownBy(() -> owned.requireOwnPublic(ME, UploadPurpose.WAR_SHOT, FILES + "x.png", "직접 올린 것만"))
			.isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_UPLOAD"))
			.hasMessage("직접 올린 것만");
	}

}
