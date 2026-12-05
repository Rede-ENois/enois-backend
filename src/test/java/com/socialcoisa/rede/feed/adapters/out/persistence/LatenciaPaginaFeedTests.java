package com.socialcoisa.rede.feed.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.feed.application.GetFeedService;
import com.socialcoisa.rede.feed.application.PostView;
import com.socialcoisa.rede.feed.application.port.out.PostRepository;
import com.socialcoisa.rede.feed.support.AmostrasDeTempo;
import com.socialcoisa.rede.feed.support.CenarioPaginaFeed;
import com.socialcoisa.rede.network.application.port.out.ConnectionRepository;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Latência local da montagem de uma página do feed com dados fixos (50 rodadas, sem cache).
 *
 * <p>O teste não falha por tempo — máquina de CI não é relógio de produção. Ele imprime
 * média/p50/p95 na linha "LATENCIA ..." do log, que é a evidência antes/depois do PR, e confirma
 * que a página continua com os mesmos itens e o mesmo JSON depois de tantas rodadas.</p>
 */
@SpringBootTest
@Transactional
class LatenciaPaginaFeedTests {

	private static final int RODADAS = 50;
	private static final int AQUECIMENTO = 10;

	@Autowired
	private GetFeedService feed;

	@Autowired
	private PostRepository posts;

	@Autowired
	private UserProfileRepository perfis;

	@Autowired
	private ConnectionRepository conexoes;

	@PersistenceContext
	private EntityManager entityManager;

	@Test
	void medeLatenciaDaPaginaComDadosFixos() {
		CenarioPaginaFeed cenario = CenarioPaginaFeed.gravar(perfis, conexoes, posts, entityManager);

		for (int i = 0; i < AQUECIMENTO; i++) {
			cenario.paginaSeguindo(feed);
		}
		String esperado = CenarioPaginaFeed.assinatura(cenario.paginaSeguindo(feed));

		long[] amostras = new long[RODADAS];
		for (int i = 0; i < RODADAS; i++) {
			long inicio = System.nanoTime();
			List<PostView> pagina = cenario.paginaSeguindo(feed);
			amostras[i] = System.nanoTime() - inicio;
			assertThat(CenarioPaginaFeed.assinatura(pagina)).isEqualTo(esperado);
		}
		List<PostView> ultima = cenario.paginaSeguindo(feed);
		assertThat(ultima).extracting(PostView::id).containsExactlyElementsOf(cenario.ordemDaPagina());

		System.out.println("LATENCIA pagina do feed " + new AmostrasDeTempo(amostras).relatorio("seguindo"));
		assertThat(ultima).hasSize(CenarioPaginaFeed.POSTS_NA_PAGINA);
	}
}