package com.socialcoisa.rede.feed.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.feed.domain.FeedTab;
import com.socialcoisa.rede.feed.domain.UserId;

/**
 * Consultas por pagina do feed. O alvo nao e a contagem exata: e que ela nao cresca com o numero de
 * posts da pagina. Uma pagina com um post e uma com vinte custam o mesmo em consultas, senao a
 * montagem e N+1 disfarcado (uma leitura por post).
 */
@SpringBootTest
@Transactional
@Import(GetFeedQueryCountTests.InspectorConfig.class)
class GetFeedQueryCountTests {

	@TestConfiguration
	static class InspectorConfig {

		@Bean
		CountingInspector countingInspector() {
			return new CountingInspector();
		}

		@Bean
		HibernatePropertiesCustomizer statementInspector(CountingInspector inspector) {
			return properties -> properties.put(AvailableSettings.STATEMENT_INSPECTOR, inspector);
		}
	}

	static class CountingInspector implements StatementInspector {

		private final ThreadLocal<List<String>> sql = new ThreadLocal<>();

		@Override
		public String inspect(String statement) {
			List<String> capturado = sql.get();
			if (capturado != null) {
				capturado.add(statement);
			}
			return statement;
		}

		void iniciar() {
			sql.set(new ArrayList<>());
		}

		List<String> encerrar() {
			try {
				return List.copyOf(sql.get());
			}
			finally {
				sql.remove();
			}
		}
	}

	@Autowired
	private GetFeedService feed;

	@Autowired
	private CountingInspector inspector;

	@Autowired
	private JdbcTemplate jdbc;

	private final String marcar = "qcf_" + UUID.randomUUID().toString().substring(0, 8);

	@Test
	void umaPaginaDoFeedNaoGastaUmaConsultaPorPost() {
		String leitor = marcar + "_leitor";
		String autor = marcar + "_autor";
		perfil(autor);
		List<String> ids = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			String autorI = marcar + "_autor_" + i;
			perfil(autorI);
			ids.add(post(autorI, "post " + i, i));
		}
		// O mesmo autor em todos: se a montagem fosse por post, a leitura de perfil repetiria.
		medir(leitor);

		List<String> sql = medir(leitor);
		long consultasDePost = sql.stream().filter(s -> s.toLowerCase().contains("from posts")).count();
		long perfis = sql.stream().filter(q -> q.toLowerCase().contains("from users ")).count();
		long sancoes = sql.stream().filter(q -> q.toLowerCase().contains("from user_sanctions")).count();
		System.out.println("QUERYCOUNT total=" + sql.size() + " users=" + perfis + " user_sanctions=" + sancoes);

		assertThat(sql)
			.as("consultas ao montar 20 posts: %s", sql)
			.hasSizeLessThan(60);
		assertThat(perfis)
			.as("leitura de perfil por pagina (NAO pode ser uma por post): %s", sql)
			.isLessThanOrEqualTo(3);
		assertThat(sancoes)
			.as("leitura de sancoes por pagina (NAO pode ser uma por post): %s", sql)
			.isLessThanOrEqualTo(2);
		assertThat(consultasDePost)
			.as("leitura da tabela de posts: %s", sql)
			.isLessThanOrEqualTo(8);
	}

	private List<String> medir(String leitor) {
		inspector.iniciar();
		try {
			feed.getFeed(new GetFeedQuery(new UserId(leitor), Optional.empty(), 20, FeedTab.ALL));
		}
		finally {
			return inspector.encerrar();
		}
	}

	private void perfil(String id) {
		Timestamp agora = Timestamp.from(Instant.now());
		jdbc.update("""
				insert into users (id, username, name, email, open_to_work, is_mentor, created_at, updated_at)
				values (?, ?, ?, ?, false, false, ?, ?)
				""", id, id, "Perfil " + id, id + "@example.invalid", agora, agora);
	}

	private String post(String autor, String conteudo, int indice) {
		String id = marcar + "_post_" + indice;
		jdbc.update("""
				insert into posts (id, author_id, type, content, created_at, visibility, reactions, comments,
				saves, shares, status) values (?, ?, 'INSIGHT', ?, ?, 'PUBLIC', 0, 0, 0, 0, 'ACTIVE')
				""", id, autor, conteudo, Timestamp.from(Instant.now().minusSeconds(indice)));
		return id;
	}
}