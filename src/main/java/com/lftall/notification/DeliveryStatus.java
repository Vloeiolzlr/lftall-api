package com.lftall.notification;

/** 알림 발송 상태 (notification_deliveries.status). 이름이 DB · API 값 그대로 (#211) */
public enum DeliveryStatus {

	PENDING, SENT, FAILED, SKIPPED;

}
