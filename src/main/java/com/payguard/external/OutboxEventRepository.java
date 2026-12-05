package com.payguard.external;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

	/**
	 * 처리할 이벤트를 잠그며 가져온다. 다른 작업자가 잠근 행은 건너뛰어(SKIP LOCKED) 같은 이벤트를 동시에 처리하지 않는다.
	 * lease가 지난 PROCESSING 이벤트는 작업자가 중단된 것으로 보고 다시 가져온다.
	 */
	@Query(value = """
			SELECT * FROM outbox_events
			WHERE status IN ('PENDING', 'PROCESSING') AND next_retry_at <= :now
			ORDER BY next_retry_at, id
			LIMIT :limit
			FOR UPDATE SKIP LOCKED""", nativeQuery = true)
	List<OutboxEvent> findDueForUpdate(Instant now, int limit);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select e from OutboxEvent e where e.id = :id")
	Optional<OutboxEvent> findByIdForUpdate(long id);
}
