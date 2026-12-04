package com.socialcoisa.rede.feed.adapters.out.persistence;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "profile_pinned_posts")
class ProfilePinnedPostJpaEntity {

	@Id
	@Column(name = "author_id", nullable = false)
	private String authorId;

	@Column(name = "post_id", nullable = false)
	private String postId;

	@Column(name = "pinned_at", nullable = false)
	private Instant pinnedAt;

	protected ProfilePinnedPostJpaEntity() {
	}

	ProfilePinnedPostJpaEntity(String authorId, String postId, Instant pinnedAt) {
		this.authorId = authorId;
		this.postId = postId;
		this.pinnedAt = pinnedAt;
	}

	String postId() {
		return postId;
	}
}
