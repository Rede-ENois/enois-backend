package com.socialcoisa.rede.feed.adapters.in.web;

import java.time.Instant;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.feed.application.port.in.ListPublicPostsUseCase;
import com.socialcoisa.rede.feed.application.port.in.ListPublicPostsUseCase.PublicPostLink;
import com.socialcoisa.rede.shared.web.CursorCodec;
import com.socialcoisa.rede.shared.web.CursorCodec.PageCursor;

/**
 * A listagem pública de posts: o que qualquer visitante, sem sessão, consegue abrir.
 *
 * <p>Existe para o sitemap do site: o Google precisa de uma lista de URLs de posts públicos para
 * descobrir o conteúdo que está fora da plataforma (é o que faz o Reddit aparecer na busca por um
 * termo). Não é o feed — devolve só id e a data da última mudança, sem autor, contadores nem
 * mídia, e nunca inclui post privado (CONNECTIONS), de canal privado, efêmero, apagado, em
 * quarentena, de blog/BUSINESS nem de autor banido.</p>
 *
 * <p>O cursor é o par (createdAt, id) codificado pelo {@link CursorCodec}: keyset, para paginar o
 * acervo inteiro sem pular nem repetir link quando duas linhas empatam no instante, e opaco para
 * não convidar a varredura por fatias arbitrárias.</p>
 */
@RestController
class PublicPostIndexController {

	private final ListPublicPostsUseCase publicPosts;
	private final CursorCodec cursorCodec;

	PublicPostIndexController(ListPublicPostsUseCase publicPosts, CursorCodec cursorCodec) {
		this.publicPosts = publicPosts;
		this.cursorCodec = cursorCodec;
	}

	@GetMapping("/feed/public")
	PublicPostsResponse publicPosts(@RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "100") int limit) {
		PageCursor page = cursorCodec.decodePage(cursor).orElse(null);
		var result = publicPosts.listPublicPosts(page == null ? null : page.instant(), page == null ? null : page.tieBreak(), limit);
		String nextCursor = result.nextBefore() == null ? null
			: cursorCodec.encodePage(result.nextBefore(), result.nextAfterId());
		List<PublicPostLinkView> items = result.items().stream()
			.map(link -> new PublicPostLinkView(link.id(), link.createdAt(), link.updatedAt()))
			.toList();
		return new PublicPostsResponse(items, nextCursor);
	}

	record PublicPostLinkView(String id, Instant createdAt, Instant updatedAt) {
	}

	record PublicPostsResponse(List<PublicPostLinkView> items, String nextCursor) {
	}
}
