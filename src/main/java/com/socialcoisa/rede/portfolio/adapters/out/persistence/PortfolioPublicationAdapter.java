package com.socialcoisa.rede.portfolio.adapters.out.persistence;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
	public Map<String, Map<Integer, String>> publishedHtml(Map<String, Integer> live) {
		if (live == null || live.isEmpty()) {
			return Map.of();
		}
		// Uma consulta para a página inteira, só a coluna `html` e sem o histórico: o banco devolve
		// donos × versões (produto cartesiano) e o filtro abaixo descarta o que não é o par de cada
		// página — o custo residual é uma coluna por linha extra, e está declarado na consulta.
		Map<String, Map<Integer, String>> byOwner = new HashMap<>();
		for (Object[] linha : jpaRepository.findPublishedHtml(live.keySet(), Set.copyOf(live.values()))) {
			String userId = (String) linha[0];
			int version = ((Number) linha[1]).intValue();
			if (live.get(userId) != null && live.get(userId) == version) {
				byOwner.computeIfAbsent(userId, owner -> new HashMap<>()).put(version, (String) linha[2]);
			}
		}
		return byOwner;
	}

	@Override
	public PortfolioPublication save(PortfolioPublication publication) {
		return jpaRepository.save(PortfolioPublicationJpaEntity.fromDomain(publication)).toDomain();
	}
}
