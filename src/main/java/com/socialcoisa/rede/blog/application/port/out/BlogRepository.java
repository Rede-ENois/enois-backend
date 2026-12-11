package com.socialcoisa.rede.blog.application.port.out;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import com.socialcoisa.rede.blog.domain.Blog;

public interface BlogRepository {

	/**
	 * Um blog na vitrine e quando ele publicou pela ultima vez (`null` = nunca). A vitrine ordena
	 * por essa data (#1283): quem publicou ha menos tempo primeiro, blog sem post no fim, e o id
	 * desempata para a pagina ser estavel entre leituras.
	 */
	record DirectoryEntry(Blog blog, Instant lastPublishedAt) {

		/**
		 * A ordem da vitrine: publicou ha menos tempo primeiro, sem post no fim. Empate (o mesmo
		 * instante, como posts criados na mesma leitura de relogio) fica com a data de criacao
		 * mais recente e depois pelo id, para a pagina ser estavel entre leituras.
		 */
		public static final Comparator<DirectoryEntry> SHOWN_FIRST = Comparator
			.comparing(DirectoryEntry::lastPublishedAt, Comparator.nullsLast(Comparator.reverseOrder()))
			.thenComparing(entry -> entry.blog().createdAt(), Comparator.nullsLast(Comparator.reverseOrder()))
			.thenComparing(entry -> entry.blog().id());
	}

	Blog save(Blog blog);

	Optional<Blog> findById(String id);

	Optional<Blog> findByUserId(String userId);

	Optional<Blog> findBySlug(String slug);

	/** Vitrine de blogs, na ordem em que devem aparecer, limitada a `limit`. */
	List<DirectoryEntry> findAll(String query, int limit);
}