package com.socialcoisa.rede.feed.application;

import java.util.Locale;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.feed.application.port.in.ModeratePostTopicUseCase;
import com.socialcoisa.rede.feed.application.port.out.AuditLogRepository;
import com.socialcoisa.rede.feed.application.port.out.FeedCacheRepository;
import com.socialcoisa.rede.feed.application.port.out.PostRepository;
import com.socialcoisa.rede.feed.domain.Post;
import com.socialcoisa.rede.feed.domain.PostId;
import com.socialcoisa.rede.feed.domain.UserId;
import com.socialcoisa.rede.preferences.domain.ContentTaxonomy;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Correção do assunto de um post pela moderação: o autor escolheu a categoria errada (ou a
 * denúncia apontou isso) e a moderação troca só o assunto, sem editar o texto nem mudar autoria.
 * Post de comunidade herda o assunto dela e não é alterado por aqui.
 */
@Service
public class ModeratePostTopicService implements ModeratePostTopicUseCase {

	private final PostRepository posts;
	private final FeedCacheRepository feedCache;
	private final AuditLogRepository audit;

	public ModeratePostTopicService(PostRepository posts, FeedCacheRepository feedCache,
			AuditLogRepository audit) {
		this.posts = posts;
		this.feedCache = feedCache;
		this.audit = audit;
	}

	@Override
	@Transactional
	public Result changeTopic(Command command) {
		Post post = posts.findById(new PostId(command.postId()))
			.orElseThrow(() -> new ApiException(404, "POST_NOT_FOUND", "Post nao encontrado."));
		if (!post.isActive()) {
			throw new ApiException(404, "POST_NOT_FOUND", "Post nao encontrado.");
		}
		if (post.communityId() != null) {
			throw new ApiException(400, "TOPIC_FROM_COMMUNITY",
				"Post em comunidade herda o assunto dela — edite o assunto da comunidade.");
		}
		String normalized = command.topic() == null ? "" : command.topic().trim().toUpperCase(Locale.ROOT);
		if (!StringUtils.hasText(normalized)) {
			throw new ApiException(400, "INVALID_TOPIC", "Escolha um assunto valido da lista.");
		}
		if (!ContentTaxonomy.TOPIC_SET.contains(normalized)) {
			throw new ApiException(400, "INVALID_TOPIC", "Assunto invalido: escolha um da lista.");
		}
		if (normalized.equals(post.topic())) {
			return new Result(post.id().value(), normalized);
		}
		Post saved = posts.save(post.withModeratedTopic(normalized));
		feedCache.removeEverywhere(saved.id());
		audit.record(new UserId(command.moderatorId()), "POST_TOPIC_MODERATED", saved.id().value(),
			"{\"topic\":\"" + normalized + "\"}");
		return new Result(saved.id().value(), normalized);
	}
}
