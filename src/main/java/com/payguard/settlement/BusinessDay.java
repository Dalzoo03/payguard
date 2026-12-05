package com.payguard.settlement;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** 정산·대사 기준일. Asia/Seoul 자정부터 다음 날 자정 전까지의 거래(created_at)를 그날로 본다. */
record BusinessDay(Instant from, Instant to) {

	static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

	static BusinessDay of(LocalDate date) {
		return new BusinessDay(date.atStartOfDay(ZONE).toInstant(), date.plusDays(1).atStartOfDay(ZONE).toInstant());
	}

	static LocalDate today() {
		return LocalDate.now(ZONE);
	}
}
