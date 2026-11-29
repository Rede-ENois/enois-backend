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
		// UMA consulta para a página inteira, e só a coluna que este caminho usa (`html`): a linha
		// traz também `blocks` (outro `longtext`), que o catálogo nunca lê daqui. Com uma consulta
		// por dono, a lista de até 50 páginas custava 50 idas ao banco; com os donos sem versão,
		// carregava o histórico inteiro de cada um.
		//
		// O banco devolve donos × versões (produto cartesiano), e o agrupamento abaixo descarta o
		// que não é o par pedido (dono A com versão que só o dono B usa). O custo residual está
		// declarado aqui de propósito: é uma coluna por linha extra, não duas.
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
