package com.lftall.war;

/** 클랜대전 신청 상태 (clan_war_requests.status). 이름이 DB · API 값 그대로 (#211) */
public enum WarRequestStatus {

	PENDING, ACCEPTED, DECLINED, EXPIRED, WITHDRAWN;

}
