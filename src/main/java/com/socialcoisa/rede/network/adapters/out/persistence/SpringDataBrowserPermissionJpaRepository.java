package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataBrowserPermissionJpaRepository extends JpaRepository<BrowserPermissionJpaEntity, String> {

	@Query("select coalesce(max(p.generation), 0) from BrowserPermissionJpaEntity p "
			+ "where p.nodeId = :nodeId and p.scope = :scope")
	long maxGeneration(@Param("nodeId") String nodeId, @Param("scope") String scope);

	@Query("select p from BrowserPermissionJpaEntity p where p.nodeId = :nodeId "
			+ "order by p.createdAt desc, p.generation desc")
	List<BrowserPermissionJpaEntity> listByNode(@Param("nodeId") String nodeId, Pageable pageable);

	@Query("select p from BrowserPermissionJpaEntity p where p.nodeId = :nodeId "
			+ "and p.revokedAt is null and p.expiresAt > :now order by p.createdAt desc, p.generation desc")
	List<BrowserPermissionJpaEntity> listActiveByNode(@Param("nodeId") String nodeId, @Param("now") Instant now);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update BrowserPermissionJpaEntity p set p.revokedAt = :now, p.revokedBy = :actor, "
			+ "p.revokedReason = :reason where p.nodeId = :nodeId and p.scope = :scope and p.revokedAt is null")
	int revokeAllByScope(@Param("nodeId") String nodeId, @Param("scope") String scope, @Param("actor") String actor,
			@Param("reason") String reason, @Param("now") Instant now);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update BrowserPermissionJpaEntity p set p.revokedAt = :now, p.revokedBy = :actor, "
			+ "p.revokedReason = :reason where p.nodeId = :nodeId and p.revokedAt is null")
	int revokeAllByNode(@Param("nodeId") String nodeId, @Param("actor") String actor, @Param("reason") String reason,
			@Param("now") Instant now);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update BrowserPermissionJpaEntity p set p.revokedAt = :now, p.revokedBy = :actor, "
			+ "p.revokedReason = :reason where p.id = :id and p.revokedAt is null")
	int revokeById(@Param("id") String id, @Param("actor") String actor, @Param("reason") String reason,
			@Param("now") Instant now);
}
