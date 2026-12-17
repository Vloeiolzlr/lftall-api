package com.lftall.common;

/** 운영자 심사 상태 (org_verifications · clan_reviews · tournaments 의 status). 이름이 DB · API 값 그대로 (#211) */
public enum ReviewStatus {

	PENDING, APPROVED, REJECTED;

}
