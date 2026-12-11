package com.socialcoisa.rede.blog.adapters.out.persistence;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataBlogJpaRepository extends JpaRepository<BlogJpaEntity, String> {

	Optional<BlogJpaEntity> findByUserId(String userId);

	Optional<BlogJpaEntity> findBySlug(String slug);

	/**
	 * Vitrine (#1283): quem publicou ha menos tempo vem primeiro. Cada linha e `{BlogJpaEntity,
	 * Instant}` — o blog e a data da ultima publicacao, que nao vive na entidade para nao desalinhar
	 * os saves das outras rotas. Blog sem post (data nula) vai para o fim; o id desempata para a
	 * pagina ser estavel entre leituras.
	 */
	@Query("""
		SELECT b FROM BlogJpaEntity b
		WHERE (:query IS NULL OR LOWER(b.title) LIKE :query ESCAPE '!'
		       OR LOWER(b.description) LIKE :query ESCAPE '!')
		ORDER BY b.createdAt DESC, b.id ASC
		""")
	List<BlogJpaEntity> findDirectory(@Param("query") String query);

	/**
	 * Ultima publicacao de cada blog da pagina (#1283): o servico ordena a vitrine por ela.
	 * Cada linha e `{blogId, data da
	 * ultima publicacao}` para o servico ordenar a pagina em memoria — a data nao vive na entidade
	 * para nao desalinhar os saves das outras rotas.
	 */
	@Query("""
		SELECT p.blogId, MAX(p.publishedAt) FROM BlogPostJpaEntity p
		WHERE p.blogId IN :blogIds
		GROUP BY p.blogId
		""")
	List<Object[]> lastPublishedByBlog(@Param("blogIds") Collection<String> blogIds);
}
