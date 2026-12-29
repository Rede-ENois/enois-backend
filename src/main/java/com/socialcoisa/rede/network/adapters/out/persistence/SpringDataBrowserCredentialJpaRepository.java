package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataBrowserCredentialJpaRepository extends JpaRepository<BrowserCredentialJpaEntity, String> {

	Optional<BrowserCredentialJpaEntity> findByCredentialHash(String credentialHash);

	@Query("select c from BrowserCredentialJpaEntity c where c.nodeId = :nodeId "
			+ "and c.revokedAt is null and c.expiresAt > :now order by c.createdAt desc")
	List<BrowserCredentialJpaEntity> findActiveByNode(@Param("nodeId") String nodeId, @Param("now") Instant now);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update BrowserCredentialJpaEntity c set c.revokedAt = :now, c.revokedBy = :actor "
			+ "where c.nodeId = :nodeId and c.revokedAt is null")
	int revokeActiveByNode(@Param("nodeId") String nodeId, @Param("actor") String actor, @Param("now") Instant now);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update BrowserCredentialJpaEntity c set c.revokedAt = :now, c.revokedBy = :actor "
			+ "where c.id = :id and c.revokedAt is null")
	int revokeById(@Param("id") String id, @Param("actor") String actor, @Param("now") Instant now);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update BrowserCredentialJpaEntity c set c.lastUsedAt = :now where c.id = :id")
	int touchLastUsed(@Param("id") String id, @Param("now") Instant now);
}
