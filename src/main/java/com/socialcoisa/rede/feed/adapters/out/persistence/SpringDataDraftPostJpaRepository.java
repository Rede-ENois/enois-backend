package com.socialcoisa.rede.feed.adapters.out.persistence;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

interface SpringDataDraftPostJpaRepository extends JpaRepository<DraftPostJpaEntity, String> {

	/**
	 * Todos os rascunhos da pessoa, do mais recente ao mais antigo. A lista de rascunhos (#1392)
	 * acabou com a unicidade por user_id: quem tem dois rascunhos não pode receber
	 * IncorrectResultSizeDataAccessException — o "mais recente" é o primeiro da lista.
	 */
	List<DraftPostJpaEntity> findByUserIdOrderByUpdatedAtDesc(String userId);

	/** Descartar "o rascunho" (sem id) apaga todos os da pessoa — a lista não deixa um para trás. */
	void deleteByUserId(String userId);
}
