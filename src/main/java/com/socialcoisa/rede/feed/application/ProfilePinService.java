package com.socialcoisa.rede.feed.application;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.feed.application.port.out.PostRepository;
import com.socialcoisa.rede.feed.application.port.out.ProfilePinRepository;
import com.socialcoisa.rede.feed.domain.AuthorIdentity;
import com.socialcoisa.rede.feed.domain.Post;
import com.socialcoisa.rede.feed.domain.PostId;
import com.socialcoisa.rede.feed.domain.PostType;
import com.socialcoisa.rede.feed.domain.UserId;
import com.socialcoisa.rede.shared.web.ApiException;

@Service
public class ProfilePinService {

	private final ProfilePinRepository pins;
	private final PostRepository posts;
	private final java.time.Clock clock;

	public ProfilePinService(ProfilePinRepository pins, PostRepository posts, java.time.Clock clock) {
		this.pins = pins;
		this.posts = posts;
		this.clock = clock;
	}

	/**
	 * Fixa um post no próprio perfil (#1139 do app). Um só por pessoa: fixar outro substitui o
	 * anterior. Só as publicações que o próprio perfil lista podem ser fixadas — mesma regra de
	 * `GET /users/{username}/posts`: do autor, texto de perfil, sem página, sem artigo e sem canal.
	 */
	public java.util.Optional<String> findPostId(UserId authorId) {
		return pins.findPostId(authorId);
	}

	@Transactional
	public void pin(UserId authorId, String postId) {
		if (postId == null || postId.isBlank()) {
			throw new ApiException(400, "BAD_REQUEST", "Informe o post.");
		}
		Post post = posts.findById(new PostId(postId.trim()))
			.filter(Post::isActive)
			.orElseThrow(() -> new ApiException(404, "POST_NOT_FOUND", "Post nao encontrado."));
		if (!post.authorId().equals(authorId)) {
			throw new ApiException(403, "FORBIDDEN", "So da para fixar uma publicacao do proprio perfil.");
		}
		// As mesmas exclusoes de findSocialByAuthor: o que nao aparece no perfil nao pode ir pro topo dele.
		if (post.type() == PostType.PAGE || post.type() == PostType.BLOG || post.channelId() != null
				|| post.authorIdentity() != AuthorIdentity.SOCIAL) {
			throw new ApiException(400, "POST_NOT_PINNABLE",
				"Publicacoes de pagina, artigo, canal privado ou assinadas pela identidade profissional "
					+ "nao podem ser fixadas no perfil.");
		}
		pins.save(authorId, post.id().value(), clock.instant());
	}

	@Transactional
	public void unpin(UserId authorId) {
		if (!pins.remove(authorId)) {
			throw new ApiException(404, "NO_PINNED_POST", "Nao ha publicacao fixada no perfil.");
		}
	}
}
