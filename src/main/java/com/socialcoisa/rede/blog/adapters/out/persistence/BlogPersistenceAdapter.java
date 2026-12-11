package com.socialcoisa.rede.blog.adapters.out.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.stereotype.Repository;

import com.socialcoisa.rede.blog.application.port.out.BlogRepository;
import com.socialcoisa.rede.blog.domain.Blog;

@Repository
class BlogPersistenceAdapter implements BlogRepository {

	private final SpringDataBlogJpaRepository springData;

	BlogPersistenceAdapter(SpringDataBlogJpaRepository springData) {
		this.springData = springData;
	}

	@Override
	public Blog save(Blog blog) {
		return springData.save(BlogJpaEntity.fromDomain(blog)).toDomain();
	}

	@Override
	public Optional<Blog> findById(String id) {
		return springData.findById(id).map(BlogJpaEntity::toDomain);
	}

	@Override
	public Optional<Blog> findByUserId(String userId) {
		return springData.findByUserId(userId).map(BlogJpaEntity::toDomain);
	}

	@Override
	public Optional<Blog> findBySlug(String slug) {
		return springData.findBySlug(slug).map(BlogJpaEntity::toDomain);
	}

	/**
	 * Vitrine ordenada pela ultima publicacao (#1283): a consulta de posts enxerga todos os blogs que
	 * casam com a busca, para quem publicou ha menos tempo subir mesmo que tenha criado o blog
	 * depois; a posicao de blog sem post (data nula) fica pelo {@link BlogRepository.DirectoryEntry}.
	 */
	@Override
	public List<BlogRepository.DirectoryEntry> findAll(String query, int limit) {
		String like = com.socialcoisa.rede.shared.web.LikePattern.contains(query);
		List<BlogJpaEntity> found = springData.findDirectory(like);
		if (found.isEmpty()) {
			return List.of();
		}
		Map<String, Instant> lastPublished = springData.lastPublishedByBlog(found.stream().map(BlogJpaEntity::id).toList())
			.stream()
			.collect(Collectors.toMap(row -> (String) row[0], row -> ((Instant) row[1])));
		return found.stream()
			.map(blog -> new BlogRepository.DirectoryEntry(blog.toDomain(), lastPublished.get(blog.id())))
			.sorted(BlogRepository.DirectoryEntry.SHOWN_FIRST)
			.limit(limit)
			.toList();
	}
}
