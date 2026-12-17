package com.lftall.inbox;

/** 신청함 요청 상태 (requests.status). 이름이 DB · API 값 그대로 (#211) */
public enum RequestStatus {

	PENDING, ACCEPTED, DECLINED, CLOSED, CANCELED;

}
