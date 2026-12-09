package com.socialcoisa.rede.coin.economy.rbu;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.socialcoisa.rede.moderation.adapters.out.persistence.UserSanctionJpaEntity;
import com.socialcoisa.rede.profile.adapters.out.persistence.UserProfileJpaEntity;

/**
 * Leitura paginada das contas PARA O RBU.
 *
 * <p>O cursor é o id (chave fixa) e a comparação é {@code >}: paginar por id nunca repete nem
 * pula uma conta que exista durante a varredura — o RBU não pode contar como "não elegível" quem
 * só chegou depois na página. A segunda consulta busca a sanção ATIVA da página inteira (uma
 * ida ao banco por lote, não uma por conta).</p>
 */
interface SpringDataRbuAccounts extends Repository<UserProfileJpaEntity, String> {

	/**
	 * A página de contas que EXISTEM para o RBU: não removidas e com identidade verificada.
	 * A exclusão (removed-) fica fora da consulta, e a decisão final é sempre da
	 * {@link RbuEligibilityPolicy} — esta é só a lista de candidatas do dia.
	 */
	@Query("select p from UserProfileJpaEntity p where p.id > :after "
		+ "and p.username not like 'removed-%' and p.emailVerifiedAt is not null order by p.id asc")
	List<UserProfileJpaEntity> pageAfter(@Param("after") String after, Pageable pageable);

	/**
	 * A MESMA ordem por id, mas para a elegibilidade: a política também precisa recusar conta nova,
	 * banida ou suspensa. A identidade já vem filtrada pela consulta (a política confere de novo).
	 */
	@Query("select p from UserProfileJpaEntity p where p.id > :after " + "and p.username not like 'removed-%' "
		+ "order by p.id asc")
	List<UserProfileJpaEntity> allAfter(@Param("after") String after, Pageable pageable);

	/** Para o resumo do painel: contas com perfil e identidade (a base possível do RBU). */
	@Query("select count(p) from UserProfileJpaEntity p where p.username not like 'removed-%' "
		+ "and p.emailVerifiedAt is not null and p.createdAt < :before")
	long countEligibleBaseBefore(@Param("before") Instant before);

	@Query("select s from UserSanctionJpaEntity s where s.userId in :userIds and s.status = "
		+ "com.socialcoisa.rede.moderation.domain.SanctionStatus.ACTIVE")
	List<UserSanctionJpaEntity> activeSanctions(@Param("userIds") List<String> userIds);

	/** Se a conta tem sanção ativa (checagem pontual: a que pode ser paga pela recuperação). */
	@Query("select count(s) from UserSanctionJpaEntity s where s.userId = :userId and s.status = "
		+ "com.socialcoisa.rede.moderation.domain.SanctionStatus.ACTIVE")
	long activeSanctionCount(@Param("userId") String userId);

	@Query("select count(p) from UserProfileJpaEntity p")
	long countProfiles();

	/** Contas criadas antes do fim do dia consultado: a base do RBU daquele dia. */
	@Query("select count(p) from UserProfileJpaEntity p where p.createdAt < :before")
	long countCreatedBefore(@Param("before") Instant before);
}