package com.socialcoisa.rede.feed.application.port.out;

import java.time.Instant;
import java.util.Optional;

import com.socialcoisa.rede.feed.domain.UserId;

/** O post fixado no topo do perfil de uma pessoa (um só; ver V394). */
public interface ProfilePinRepository {

	void save(UserId authorId, String postId, Instant pinnedAt);

	Optional<String> findPostId(UserId authorId);

	boolean remove(UserId authorId);
}
