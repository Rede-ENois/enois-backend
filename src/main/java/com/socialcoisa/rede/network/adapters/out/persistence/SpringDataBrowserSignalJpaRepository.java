package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataBrowserSignalJpaRepository extends JpaRepository<BrowserSignalJpaEntity, String> {

	@Query("select s from BrowserSignalJpaEntity s where s.toNodeId = :to and s.expiresAt > :now "
			+ "order by s.createdAt asc, s.id asc")
	List<BrowserSignalJpaEntity> listPending(@Param("to") String toNodeId, @Param("now") Instant now,
			Pageable pageable);

	@Query("select s from BrowserSignalJpaEntity s where s.toNodeId = :to and s.sessionId = :session "
			+ "and s.expiresAt > :now order by s.createdAt asc, s.id asc")
	List<BrowserSignalJpaEntity> listPendingBySession(@Param("to") String toNodeId,
			@Param("session") String sessionId, @Param("now") Instant now, Pageable pageable);

	@Query("select count(s) from BrowserSignalJpaEntity s where s.toNodeId = :to and s.expiresAt > :now")
	long countPending(@Param("to") String toNodeId, @Param("now") Instant now);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("delete from BrowserSignalJpaEntity s where s.id = :id and s.toNodeId = :to")
	int deleteForTarget(@Param("id") String id, @Param("to") String toNodeId);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("delete from BrowserSignalJpaEntity s where s.expiresAt <= :now")
	int deleteExpired(@Param("now") Instant now);
}
