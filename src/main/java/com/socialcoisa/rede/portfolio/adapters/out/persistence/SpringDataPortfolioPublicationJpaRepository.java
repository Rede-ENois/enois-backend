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
	 * O {@code html} das versões que a lista pública vai usar, dos donos informados.
	 *
	 * <p><b>Projeção, não entidade.</b> A linha tem duas colunas {@code longtext} — {@code html} e
	 * {@code blocks} —, e este caminho só usa o {@code html}. A entidade lia o {@code blocks} de
	 * cada linha para descartá-lo; a projeção traz a coluna que é usada. O filtro continua sendo
	 * dois conjuntos ({@code userId in (…) and version in (…)}): o banco avalia o produto
	 * cartesiano e o adaptador descarta o que não é o par de cada página — o custo residual é
	 * <b>uma</b> coluna por linha extra, e está declarado aqui.</p>
	 *
	 * <p>O rascunho nunca vira versão, então não aparece aqui.</p>
	 */
	@Query("""
		select p.userId as userId, p.version as version, p.html as html
		from PortfolioPublicationJpaEntity p
		where p.userId in :userIds and p.version in :versions
		""")
	List<Object[]> findPublishedHtml(@Param("userIds") Collection<String> userIds,
			@Param("versions") Collection<Integer> versions);
}
