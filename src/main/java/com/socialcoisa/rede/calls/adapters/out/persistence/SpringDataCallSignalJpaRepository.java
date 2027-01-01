package com.socialcoisa.rede.calls.adapters.out.persistence;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataCallSignalJpaRepository extends JpaRepository<CallSignalJpaEntity, Long> {

	@Query("SELECT s FROM CallSignalJpaEntity s WHERE s.callId = :callId AND s.toUserId = :toUserId "
			+ "AND s.id > :afterId AND s.createdAt >= :createdAfter ORDER BY s.id ASC")
	List<CallSignalJpaEntity> inbox(@Param("callId") String callId, @Param("toUserId") String toUserId,
			@Param("afterId") long afterId, @Param("createdAfter") Instant createdAfter, Pageable pageable);

	@Modifying
	@Query("DELETE FROM CallSignalJpaEntity s WHERE s.createdAt < :cutoff")
	int deleteCreatedBefore(@Param("cutoff") Instant cutoff);
}
