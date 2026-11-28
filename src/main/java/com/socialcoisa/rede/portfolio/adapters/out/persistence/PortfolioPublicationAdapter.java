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
		// UMA consulta para a página inteira: os donos e as versões pedidas viajam juntos, e o
		// agrupamento abaixo descarta qualquer linha que não seja o par pedido (dono A com versão
		// que só o dono B usa). Com uma consulta por dono, a lista de até 50 páginas custava 50
		// idas ao banco; com a lista de donos sem versão, carregava o histórico inteiro de cada um.
		Map<String, Map<Integer, String>> byOwner = new HashMap<>();
		for (PortfolioPublication publication : jpaRepository
			.findPublished(live.keySet(), Set.copyOf(live.values())).stream()
			.map(PortfolioPublicationJpaEntity::toDomain)
			.toList()) {
			if (live.get(publication.userId()) == publication.version()) {
				byOwner.computeIfAbsent(publication.userId(), owner -> new HashMap<>())
					.put(publication.version(), publication.html());
			}
		}
		return byOwner;
	}


	@Override
	public PortfolioPublication save(PortfolioPublication publication) {
		return jpaRepository.save(PortfolioPublicationJpaEntity.fromDomain(publication)).toDomain();
	}
}
