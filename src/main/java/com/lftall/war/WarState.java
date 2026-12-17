package com.lftall.war;

/** 클랜대전 진행 단계 (clan_wars.state). 이름이 DB · API 값 그대로 (#211) */
public enum WarState {

	PROPOSED, SCHEDULED, REPORTING, DISPUTE, DONE, CANCELED;

}
