package com.socialcoisa.rede.feed.adapters.out.persistence;

import java.time.Instant;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import com.socialcoisa.rede.feed.application.port.out.ProfilePinRepository;
import com.socialcoisa.rede.feed.domain.UserId;

@Repository
class ProfilePinPersistenceAdapter implements ProfilePinRepository {

	private final SpringDataProfilePinnedPostJpaRepository repository;

	ProfilePinPersistenceAdapter(SpringDataProfilePinnedPostJpaRepository repository) {
		this.repository = repository;
	}

	@Override
	public void save(UserId authorId, String postId, Instant pinnedAt) {
		// O id é o autor: salvar substitui o fixado anterior na mesma transação.
		repository.save(new ProfilePinnedPostJpaEntity(authorId.value(), postId, pinnedAt));
	}

	@Override
	public Optional<String> findPostId(UserId authorId) {
		return repository.findById(authorId.value()).map(ProfilePinnedPostJpaEntity::postId);
	}

	@Override
	public boolean remove(UserId authorId) {
		if (!repository.existsById(authorId.value())) return false;
		repository.deleteById(authorId.value());
		return true;
	}
}
