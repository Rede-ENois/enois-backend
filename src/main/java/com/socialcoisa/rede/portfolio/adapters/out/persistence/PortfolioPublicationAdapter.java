package com.socialcoisa.rede.portfolio.adapters.out.persistence;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import com.socialcoisa.rede.portfolio.application.port.out.PortfolioPublicationRepository;
import com.socialcoisa.rede.portfolio.domain.PortfolioPublication;

@Repository
class PortfolioPublicationAdapter implements PortfolioPublicationRepository {

	private final SpringDataPortfolioPublicationJpaRepository jpaRepository;

	PortfolioPublicationAdapter(SpringDataPortfolioPublicationJpaRepository jpaRepository) {
		this.jpaRepository = jpaRepository;
	}

	@Override
	public Optional<PortfolioPublication> findByVersion(String userId, int version) {
		return jpaRepository.findByUserIdAndVersion(userId, version).map(PortfolioPublicationJpaEntity::toDomain);
	}

	@Override
	public Optional<PortfolioPublication> findLatest(String userId) {
		return jpaRepository.findFirstByUserIdOrderByVersionDesc(userId)
			.map(PortfolioPublicationJpaEntity::toDomain);
	}

	@Override
	public Map<String, Map<Integer, String>> publishedHtml(Collection<String> userIds, Collection<Integer> versions) {
		if (userIds.isEmpty() || versions.isEmpty()) {
			return Map.of();
		}
		// Só o `html` sai do banco: a linha também tem `blocks` (outro `longtext`), que o catálogo
		// não lê por este caminho. O banco devolve donos × versões; o filtro abaixo descarta o que
		// não é o par de cada página, ao custo de uma coluna por linha extra.
		Map<String, Map<Integer, String>> byOwner = new HashMap<>();
		for (Object[] linha : jpaRepository.findPublishedHtml(userIds, versions)) {
			byOwner.computeIfAbsent((String) linha[0], owner -> new HashMap<>())
				.put(((Number) linha[1]).intValue(), (String) linha[2]);
		}
		return byOwner;
	}

	@Override
	public PortfolioPublication save(PortfolioPublication publication) {
		return jpaRepository.save(PortfolioPublicationJpaEntity.fromDomain(publication)).toDomain();
	}
}
