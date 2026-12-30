package com.socialcoisa.rede.feed.application;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.feed.application.port.in.ListPublicPostsUseCase;
import com.socialcoisa.rede.feed.application.port.out.PostRepository;
import com.socialcoisa.rede.feed.domain.Post;
import com.socialcoisa.rede.shared.sanctions.SanctionGateReader;

/**
 * A listagem pública de posts: o que qualquer visitante, sem sessão, consegue abrir.
 *
 * <p>Serve ao sitemap do site, não a uma tela. O recorte de elegibilidade mora no repositório
 * (ativo, PUBLIC, sem canal privado, sem efêmero/BLOG/BUSINESS); aqui ficam só o teto de página e
 * a exclusão de post de autor banido — o conteúdo banido existe e é legível, mas o perfil não, e
 * a listagem de descoberta não deve mandar o rastreador para um perfil que responde 404.</p>
 */
@Service
public class GetPublicPostsService implements ListPublicPostsUseCase {

	/** Teto da página: 500 links ≈ 40 KB de JSON; o rastreador pagina o resto. */
	static final int MAX_PAGE_SIZE = 500;

	/** Piso do pedido: página vazia paga uma consulta ao banco para nada. */
	private static final int MIN_PAGE_SIZE = 1;

	/** Sentinela do começo: maior que qualquer createdAt gravado. */
	private static final Instant BEGINNING = Instant.parse("9999-12-31T23:59:59Z");

	/** Sentinela do desempate: maior que qualquer id (hex), para o começo pegar o mais novo. */
	private static final String GREATEST_ID = "~";

	private final PostRepository postRepository;
	private final SanctionGateReader sanctionGate;

	public GetPublicPostsService(PostRepository postRepository, SanctionGateReader sanctionGate) {
		this.postRepository = postRepository;
		this.sanctionGate = sanctionGate;
	}

	@Override
	@Transactional(readOnly = true)
	public PublicPostsPage listPublicPosts(Instant before, String afterId, int limit) {
		int pageSize = Math.clamp(limit, MIN_PAGE_SIZE, MAX_PAGE_SIZE);
		Instant cursor = before == null ? BEGINNING : before;
		String after = afterId == null || afterId.isBlank() ? GREATEST_ID : afterId;
		// Uma linha a mais que a página: a que sobra diz que existe continuação, sem um COUNT. O
		// cursor é EXCLUSIVO em (createdAt, id), então a continuação sai da última linha entregue.
		List<Post> raw = postRepository.findPubliclyReadable(cursor, after, pageSize + 1);
		// Em lote: antes cada post da página disparava uma consulta própria de sanção (até 501
		// leituras para uma página do sitemap) e a rota passava de 1s.
		Set<String> bannedAuthors = raw.isEmpty() ? Set.of()
			: sanctionGate.bannedAmong(
				raw.stream().map(post -> post.authorId().value()).collect(Collectors.toSet()));
		List<Post> visible = raw.stream()
			.filter(post -> !bannedAuthors.contains(post.authorId().value()))
			.toList();
		List<Post> page = visible.stream().limit(pageSize).toList();
		List<PublicPostLink> items = page.stream()
			.map(post -> new PublicPostLink(post.id().value(), post.createdAt(),
				post.editedAt() != null && post.editedAt().isAfter(post.createdAt()) ? post.editedAt()
					: post.createdAt()))
			.toList();
		// A janela do banco encheu (raw == pageSize + 1) = pode haver mais. Continua da última
		// linha ENTREGUE (o próximo pedido relê a sobra, que é idempotente); se a página ficou
		// vazia porque só havia banidos na janela, continua do fim do que o banco leu, senão o
		// cursor nunca avançaria. Fora disso, acabou.
		boolean windowFull = raw.size() > pageSize;
		Post boundary = !windowFull ? null : page.isEmpty() ? raw.getLast() : page.getLast();
		return new PublicPostsPage(items, boundary == null ? null : boundary.createdAt(),
			boundary == null ? null : boundary.id().value());
	}
}
