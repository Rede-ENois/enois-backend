package com.socialcoisa.rede.feed.support;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.socialcoisa.rede.feed.application.GetFeedQuery;
import com.socialcoisa.rede.feed.application.GetFeedService;
import com.socialcoisa.rede.feed.application.PostView;
import com.socialcoisa.rede.feed.application.port.out.PostRepository;
import com.socialcoisa.rede.feed.domain.FeedTab;
import com.socialcoisa.rede.feed.domain.Post;
import com.socialcoisa.rede.feed.domain.PostId;
import com.socialcoisa.rede.feed.domain.PostType;
import com.socialcoisa.rede.feed.domain.UserId;
import com.socialcoisa.rede.network.application.port.out.ConnectionRepository;
import com.socialcoisa.rede.network.domain.UserConnection;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;

import jakarta.persistence.EntityManager;

/**
 * Cenário fixo de uma página do feed usado pelas provas de consultas: um leitor, dez autores que
 * ele segue (um post cada, com tag), quatro reposts com opinião apontando para esses posts, um
 * repost citando um post de autor FORA da página e um post citado sem autor na página.
 *
 * <p>O cenário mistura os casos de citação que o feed monta: autor já carregado na página, autor
 * fora dela (precisa de leitura própria) e post citado que não é post de ninguém da página.</p>
 */
public final class CenarioPaginaFeed {

	public static final Instant DATA = Instant.parse("2024-01-01T00:00:00Z");

	/** Dez posts: enche a página padrão (limite 10). */
	public static final int POSTS_NA_PAGINA = 10;

	private final String prefixo;
	private final UserId leitor;
	private final List<String> autores = new ArrayList<>();
	private final List<String> ids = new ArrayList<>();

	private CenarioPaginaFeed(String prefixo, UserId leitor) {
		this.prefixo = prefixo;
		this.leitor = leitor;
	}

	/** Grava o cenário com prefixo único: dois testes no mesmo banco (H2 em memória) não se enxergam. */
	public static CenarioPaginaFeed gravar(UserProfileRepository perfis, ConnectionRepository conexoes,
			PostRepository posts, EntityManager entityManager) {
		String prefixo = "pagina_" + UUID.randomUUID().toString().substring(0, 8);
		UserId leitor = new UserId(prefixo + "_leitor");
		CenarioPaginaFeed cenario = new CenarioPaginaFeed(prefixo, leitor);
		perfis.save(UserProfile.create(leitor.value(), leitor.value(), "contato_" + leitor.value(), "Leitor", null,
			DATA));
		for (int i = 0; i < POSTS_NA_PAGINA; i++) {
			String autor = prefixo + "_autor_" + i;
			perfis.save(UserProfile.create(autor, autor, "contato_" + autor, "Autor " + i, null, DATA));
			conexoes.save(UserConnection.request(leitor.value(), autor, DATA).accept(DATA));
			posts.save(Post.publish(new PostId(prefixo + "_post_" + i), new UserId(autor), PostType.INSIGHT,
				"Publicação de teste", null, List.of("tag_" + i), List.of(), null, DATA.minusSeconds(i)));
			cenario.autores.add(autor);
			cenario.ids.add(prefixo + "_post_" + i);
		}
		// Reposts com opinião citando os quatro primeiros posts (autores já na página).
		for (int i = 4; i < 8; i++) {
			posts.save(Post.publish(new PostId(prefixo + "_repost_" + i), new UserId(prefixo + "_autor_" + i),
				PostType.INSIGHT, "Opinião", null, List.of(), List.of(), null, DATA.minusSeconds(100 + i))
				.markRepostOf(prefixo + "_post_" + (i - 4), cenario.autores.get(i - 4), true));
		}
		// Citação de um autor FORA da página (repost mais novo, para não empatar com o post 1 na
		// ordenação por data). É o caso que exige a leitura própria dos autores das citações.
		perfis.save(UserProfile.create(prefixo + "_fora", prefixo + "_fora", "contato_fora", "Fora", null, DATA));
		posts.save(Post.publish(new PostId(prefixo + "_citado_fora"), new UserId(prefixo + "_fora"),
			PostType.INSIGHT, "Citado de fora", null, List.of(), List.of(), null, DATA.minusSeconds(500)));
		posts.save(Post.publish(new PostId(prefixo + "_repost_fora"), new UserId(cenario.autores.get(0)),
			PostType.INSIGHT, "Opinião de fora", null, List.of(), List.of(), null, DATA.plusSeconds(60))
			.markRepostOf(prefixo + "_citado_fora", prefixo + "_fora", true));
		entityManager.flush();
		entityManager.clear();
		return cenario;
	}

	/** Uma página do "Seguindo" (o caminho do "Para você") para o leitor do cenário. */
	public List<PostView> paginaSeguindo(GetFeedService feed) {
		return feed.getFeed(new GetFeedQuery(leitor, Optional.empty(), POSTS_NA_PAGINA, FeedTab.FOLLOWING)).items();
	}

	/**
	 * Ordem esperada da página: o repost que cita o autor de fora é o mais novo e abre a página; os
	 * posts seguem em ordem de data e a página corta no limite (o mais antigo fica de fora).
	 */
	public List<String> ordemDaPagina() {
		List<String> ordem = new ArrayList<>(ids.subList(0, POSTS_NA_PAGINA - 1));
		ordem.add(0, prefixo + "_repost_fora");
		return ordem;
	}

	/** Comparação estável do que o cliente recebe: cada item vira uma linha de campos do PostView. */
	public static String assinatura(List<PostView> views) {
		return views.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining("\n"));
	}
}