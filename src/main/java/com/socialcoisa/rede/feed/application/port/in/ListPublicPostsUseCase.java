package com.socialcoisa.rede.feed.application.port.in;

import java.time.Instant;
import java.util.List;

/**
 * Lista o que qualquer visitante, sem sessão, consegue abrir no feed — a fonte do sitemap do site.
 *
 * <p>Não é um feed: quem lê é um rastreador que precisa só de (id, última alteração) para montar
 * os links. Por isso a resposta é enxuta e não passa pelo enriquecimento (autor, contadores,
 * mídia): paginar o acervo inteiro numa rota pública não pode custar o mesmo que montar a tela.</p>
 */
public interface ListPublicPostsUseCase {

	/**
	 * Uma página de posts públicos, do mais novo para o mais antigo. O cursor é o par
	 * (createdAt, id) da última linha entregue — keyset, para o empate do instante não pular nem
	 * repetir link. {@code null} começa do mais novo; {@code limit} é limitado pelo teto da rota.
	 */
	PublicPostsPage listPublicPosts(Instant before, String afterId, int limit);

	/** Um link público: o id decide a URL ({@code /post/{id}}) e o instante, o {@code lastmod}. */
	record PublicPostLink(String id, Instant createdAt, Instant updatedAt) {
	}

	/** Página da listagem: os links e a data que abre a página seguinte (null = acabou). */
	record PublicPostsPage(List<PublicPostLink> items, Instant nextBefore, String nextAfterId) {
	}
}
