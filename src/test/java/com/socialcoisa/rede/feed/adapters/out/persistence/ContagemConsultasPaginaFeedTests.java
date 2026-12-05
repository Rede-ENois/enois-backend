package com.socialcoisa.rede.feed.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.feed.application.GetFeedService;
import com.socialcoisa.rede.feed.application.PostView;
import com.socialcoisa.rede.feed.application.port.out.PostRepository;
import com.socialcoisa.rede.feed.support.CenarioPaginaFeed;
import com.socialcoisa.rede.feed.support.SqlDoFeed;
import com.socialcoisa.rede.network.application.port.out.ConnectionRepository;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Prova de consultas por página: quantas leituras a montagem de UMA página faz, por conceito.
 *
 * <p>O teto abaixo é a linha de base medida, não um número inventado: cada tabela listada é lida no
 * máximo uma vez por página — uma consulta em lote para o conceito inteiro (reações têm duas: a do
 * visitante e a contagem). Se um recurso novo voltar a consultar por item — o N+1 — algum destes
 * números sobe e o teste avisa antes de virar latência em produção.</p>
 *
 * <p>Antes da consolidação a mesma página emitia <b>30</b> consultas: as citações dos reposts
 * voltavam a consultar posts, tags, mídia e perfis que a página já tinha carregado (detalhe + tags +
 * mídia + perfil e as três coleções por autor citado).</p>
 */
@SpringBootTest(properties = {
		"spring.jpa.properties.hibernate.cache.use_second_level_cache=false",
		"spring.jpa.properties.hibernate.cache.use_query_cache=false" })
@Import(ContagemConsultasPaginaFeedTests.ConfiguracaoInspetor.class)
@Transactional
class ContagemConsultasPaginaFeedTests {

	/** Teto medido depois da consolidação — cada item da lista é uma leitura da página inteira. */
	private static final int TETO_DE_LEITURAS_DA_PAGINA = 24;

	@TestConfiguration
	static class ConfiguracaoInspetor {

		@Bean
		SqlDoFeed sqlDoFeed() {
			return new SqlDoFeed();
		}

		@Bean
		HibernatePropertiesCustomizer inspectorHibernate(SqlDoFeed inspector) {
			return properties -> properties.put(AvailableSettings.STATEMENT_INSPECTOR, inspector);
		}
	}

	@Autowired
	private GetFeedService feed;

	@Autowired
	private PostRepository posts;

	@Autowired
	private UserProfileRepository perfis;

	@Autowired
	private ConnectionRepository conexoes;

	@Autowired
	private SqlDoFeed sql;

	@PersistenceContext
	private EntityManager entityManager;

	@Test
	void umaPaginaDoSeguindoLeCadaConceitoEmUmaConsulta() {
		CenarioPaginaFeed cenario = CenarioPaginaFeed.gravar(perfis, conexoes, posts, entityManager);

		List<String> consultas;
		List<PostView> pagina;
		sql.iniciar();
		try {
			pagina = cenario.paginaSeguindo(feed);
		}
		finally {
			consultas = sql.encerrar();
		}

		assertThat(pagina).extracting(PostView::id).containsExactlyElementsOf(cenario.ordemDaPagina());
		// Uma leitura por conceito. "posts" cobre a janela da página E as citações dos reposts (a
		// citação de quem já está na página vem da mesma carga); "users" (UserProfileJpaEntity) cobre
		// os autores da página e o autor da citação que está fora dela.
		assertThat(SqlDoFeed.consultasEm(consultas, "posts")).as("posts: %s", SqlDoFeed.resumo(consultas))
			.isEqualTo(1);
		assertThat(SqlDoFeed.consultasEm(consultas, "post_tags")).as("tags: %s", SqlDoFeed.resumo(consultas))
			.isEqualTo(1);
		assertThat(SqlDoFeed.consultasEm(consultas, "post_media")).as("mídia: %s", SqlDoFeed.resumo(consultas))
			.isEqualTo(1);
		assertThat(SqlDoFeed.consultasEm(consultas, "users")).as("perfis: %s", SqlDoFeed.resumo(consultas))
			.isEqualTo(1);
		assertThat(SqlDoFeed.consultasEm(consultas, "user_skills")).as("skills: %s", SqlDoFeed.resumo(consultas))
			.isEqualTo(1);
		assertThat(SqlDoFeed.consultasEm(consultas, "user_goals")).as("metas: %s", SqlDoFeed.resumo(consultas))
			.isEqualTo(1);
		assertThat(SqlDoFeed.consultasEm(consultas, "user_external_links"))
			.as("links: %s", SqlDoFeed.resumo(consultas)).isEqualTo(1);
		assertThat(SqlDoFeed.consultasEm(consultas, "reactions")).as("reações: %s", SqlDoFeed.resumo(consultas))
			.isEqualTo(2);
		assertThat(consultas).as("leituras da página: %s", SqlDoFeed.resumo(consultas))
			.hasSizeLessThanOrEqualTo(TETO_DE_LEITURAS_DA_PAGINA);
	}
}