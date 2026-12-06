package com.payguard.external;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 주기적으로 Outbox를 처리한다. 테스트는 payguard.outbox.scheduler.enabled=false로 끄고 작업자를 직접 호출한다. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "payguard.outbox.scheduler.enabled", havingValue = "true", matchIfMissing = true)
class OutboxScheduler {

	private final OutboxWorker worker;

	OutboxScheduler(OutboxWorker worker) {
		this.worker = worker;
	}

	@Scheduled(fixedDelayString = "${payguard.outbox.poll-interval-ms:1000}")
	void poll() {
		worker.processDue();
	}
}
