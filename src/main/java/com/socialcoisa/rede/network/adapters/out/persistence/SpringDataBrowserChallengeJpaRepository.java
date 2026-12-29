package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataBrowserChallengeJpaRepository extends JpaRepository<BrowserChallengeJpaEntity, String> {

	@Query("select c from BrowserChallengeJpaEntity c where c.id = :id")
	Optional<BrowserChallengeJpaEntity> findChallenge(@Param("id") String id);

	/**
	 * Consome o desafio de forma condicional: usado, expirado ou já consumido não casa e devolve 0.
	 * É a trava atômica contra replay — a checagem em memória sozinha perderia a corrida entre duas
	 * requisições com a mesma assinatura.
	 */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update BrowserChallengeJpaEntity c set c.usedAt = :now "
			+ "where c.id = :id and c.usedAt is null and c.expiresAt > :now")
	int markUsed(@Param("id") String id, @Param("now") Instant now);
}
