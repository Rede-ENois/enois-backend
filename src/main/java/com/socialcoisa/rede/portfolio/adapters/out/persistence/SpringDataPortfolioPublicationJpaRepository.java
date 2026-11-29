package com.socialcoisa.rede.portfolio.adapters.out.persistence;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataPortfolioPublicationJpaRepository extends JpaRepository<PortfolioPublicationJpaEntity, String> {

	Optional<PortfolioPublicationJpaEntity> findByUserIdAndVersion(String userId, int version);

	Optional<PortfolioPublicationJpaEntity> findFirstByUserIdOrderByVersionDesc(String userId);

	/**
	 * O {@code html} das publicações dos donos e versões informados, para o título da lista.
	 *
	 * <p><b>Projeção, não entidade.</b> A linha tem duas colunas {@code longtext} — {@code html} e
	 * {@code blocks} —, e este caminho só usa o {@code html}; carregar a entidade lia o
	 * {@code blocks} inteiro de cada linha para descartá-lo. O filtro continua sendo dois conjuntos
	 * ({@code userId in (…) and version in (…)}), que avalia o produto cartesiano — o adaptador
	 * descarta o que não é o par pedido —, mas o custo de cada linha extra passa a ser a coluna que
	 * ele usa, não as duas.</p>
	 */
	@Query("""
		select p.userId as userId, p.version as version, p.html as html
		from PortfolioPublicationJpaEntity p
		where p.userId in :userIds and p.version in :versions
		""")
	List<Object[]> findPublishedHtml(@Param("userIds") Collection<String> userIds,
			@Param("versions") Collection<Integer> versions);
}
