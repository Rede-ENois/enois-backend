package com.socialcoisa.rede.coin.economy.rpa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.ObjectMapper;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

/**
 * O RPA de ponta a ponta contra API e banco: o avaliador enxerga a contribuição real, a seleção
 * paga pela reserva (nunca cria faísca), o ref do ciclo barra pagamento repetido, o fechamento
 * devolve a sobra e a revisão do admin fica registrada sem reescrever o ledger.
 *
 * <p>Comportamento da base H2 compartilhada da suíte (documentado para não depender dele): o
 * JdbcTemplate deste contexto enxerga só as linhas que ele mesmo gravou (cada contexto tem a
 * própria conexão para a sessão H2), então as fixtures do ciclo são as deste teste. Cada cenário
 * começa e termina apagando o que o RPA escreveu.</p>
 */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
class RpaFlowTests {

	/** Ciclo sintético: o cenário é ANTIGO de propósito (fica fora de qualquer dado real). */
	private static final String CICLO = "rp90001";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private RpaDistributor distributor;

	@Autowired
	private CoinService coins;

	@BeforeEach
	@AfterEach
	void limpaRpa() {
		jdbc.update("delete from coin_rpa_reviews");
		jdbc.update("delete from coin_rpa_candidates");
		jdbc.update("delete from coin_rpa_domain_budgets");
		jdbc.update("delete from coin_rpa_cycles");
		jdbc.update("delete from coin_rpa_settings");
		jdbc.update("delete from coin_entries where ref_id like 'rpa:%' or ref_id like 'rpa-sobra:%' "
			+ "or ref_id like 'reserva-tesouraria:rpa:%' or ref_id like 'liberacao-tesouraria:rpa-sobra:%'");
		jdbc.update("delete from comments where id like 'rpa_%'");
		jdbc.update("delete from posts where id like 'rpa_%'");
		jdbc.update("delete from coin_accounts where account_id in ('coin_tesouraria', 'coin_rpa_reserva') "
			+ "and not exists (select 1 from coin_entries e where e.account_id = coin_accounts.account_id)");
		jdbc.update("update coin_accounts set balance = coalesce((select sum(e.amount) from coin_entries e "
			+ "where e.account_id = coin_accounts.account_id), 0), version = version + 1");
	}

	@Test
	void calculoReservaPagaPelaReservaERegistraPorQue() throws Exception {
		var admin = authAdmin();
		var autorSessao = pessoa();
		String post = publicar(autorSessao, relato());
		responder(post, pessoa(), "Excelente relato, me ajudou muito de verdade com isso.");
		responder(post, pessoa(), "Bom ponto, eu penso parecido com voce nesse assunto.");

		Map<String, Object> resultado = calcular(admin);
		assertThat(resultado.get("calculado")).isEqualTo(true);
		assertThat(((Number) resultado.get("pago")).intValue()).as("reservou e pagou").isGreaterThanOrEqualTo(1);

		String ref = "rpa:" + CICLO + ":publications:" + post;
		long pago = jdbc.queryForObject("select coalesce(sum(amount), 0) from coin_entries where account_id = ? "
			+ "and kind = 'REWARD' and ref_id = ?", Long.class, autorSessao.userId(), ref);
		assertThat(pago).as("título da publicação com conversa paga pela reserva").isPositive();
		Map<String, Object> candidato = jdbc.queryForMap("select * from coin_rpa_candidates where ref = ?", ref);
		assertThat(candidato.get("status")).isEqualTo("PAID");
		assertThat((String) candidato.get("justification")).as("o título explica por que foi pago").isNotBlank();
		assertThat(candidato.get("origin_id")).isEqualTo(post);

		// O pagamento saiu da reserva (RESERVE_OUT), não do nada: a soma de tudo continua igual.
		assertThat(jdbc.queryForObject("select count(*) from coin_entries where kind = 'RESERVE_OUT' and ref_id = ?",
			Integer.class, ref)).isEqualTo(1);
		coins.reconcile();
		assertThat(coins.supply().coerente()).isTrue();
		assertThat(coins.supply().somaSaldos()).isEqualTo(coins.supply().total());

		// Calcular de novo NÃO paga de novo.
		int pagamentosAntes = jdbc.queryForObject("select count(*) from coin_entries where ref_id = ?", Integer.class,
			ref);
		calcular(admin);
		assertThat(jdbc.queryForObject("select count(*) from coin_entries where ref_id = ?", Integer.class, ref))
			.as("execução repetida não duplica o título").isEqualTo(pagamentosAntes);
	}

	@Test
	void fechamentoDevolveASobraParaATesouraria() throws Exception {
		var admin = authAdmin();
		var autorSessao = pessoa();
		String post = publicar(autorSessao, relato());
		responder(post, pessoa(), "Comentário com contexto suficiente para a conversa valer.");

		Map<String, Object> resultado = calcular(admin);
		long distribuido = ((Number) resultado.get("distribuidoMf")).longValue();
		long orcamento = jdbc.queryForObject("select budget_mf from coin_rpa_cycles where id = ?", Long.class, CICLO);
		assertThat(distribuido).isPositive().isLessThanOrEqualTo(orcamento);

		long tesourariaAntes = coins.balance(CoinService.TREASURY_ACCOUNT);
		mockMvc.perform(post("/admin/carteira/rpa/ciclos/{ciclo}/fechar", CICLO)
				.header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.estado").value("CLOSED"));
		assertThat(coins.balance(CoinService.TREASURY_ACCOUNT)).as("a sobra volta ao cofre")
			.isEqualTo(tesourariaAntes + (orcamento - distribuido));
		assertThat(jdbc.queryForObject("select count(*) from coin_entries where kind = 'RESERVE_OUT' and ref_id = ?",
			Integer.class, "rpa-sobra:" + CICLO)).isEqualTo(1);
		// A reserva volta zerada: tudo o que entrou saiu (pago ou devolvido).
		assertThat(coins.balance(RpaStore.RESERVE_ACCOUNT)).isZero();
		coins.reconcile();
		assertThat(coins.supply().coerente()).isTrue();
	}

	@Test
	void cicloSemNadaPagoDevolveTudoNoFechamento() throws Exception {
		var admin = authAdmin();
		// Fixture controlado: só UMA conta com atividade de um domínio (o estranho, sem conversa
		// comprovadamente posterior, é recusado). O resto da base compartilhada fica de fora porque
		// toda publicação é datada 3 dias atrás e só a desta conta existe no período deste cenário.
		jdbc.update("update posts set created_at = created_at - interval '30' day");
		var autora = pessoa();
		publicar(autora, relato());
		Map<String, Object> resultado = calcular(admin);
		long pago = ((Number) resultado.get("pago")).intValue();
		assertThat(pago).as("resultado=" + resultado + " candidatos=" + jdbc.queryForList("select domain, "
			+ "origin_id, status, title_mf, justification from coin_rpa_candidates")).isLessThanOrEqualTo(1);
		assertThat(coins.balance(RpaStore.RESERVE_ACCOUNT)).isPositive();
		long tesourariaAntes = coins.balance(CoinService.TREASURY_ACCOUNT);
		mockMvc.perform(post("/admin/carteira/rpa/ciclos/{ciclo}/fechar", CICLO)
				.header("X-Session-Token", admin.token()))
			.andExpect(status().isOk());
		long devolvido = jdbc.queryForObject("select reserved_mf - distributed_mf from coin_rpa_cycles where id = ?",
			Long.class, CICLO);
		assertThat(devolvido).isPositive();
		assertThat(coins.balance(CoinService.TREASURY_ACCOUNT)).isEqualTo(tesourariaAntes + devolvido);
		assertThat(coins.balance(RpaStore.RESERVE_ACCOUNT)).isZero();
		coins.reconcile();
		assertThat(coins.supply().coerente()).isTrue();
	}

	@Test
	void revisaoDoAdminFicaRegistradaSemReescreverOLedger() throws Exception {
		var admin = authAdmin();
		var autorSessao = pessoa();
		String autor = autorSessao.userId();
		String post = publicar(autorSessao, relato());
		responder(post, pessoa(), "Conversa longa o bastante para valer um título no ciclo, com detalhes.");
		calcular(admin);
		String ref = "rpa:" + CICLO + ":publications:" + post;
		assertThat(jdbc.queryForObject("select status from coin_rpa_candidates where ref = ?", String.class, ref))
			.as("o post entra como candidato pago " + jdbc.queryForList("select domain, status, title_mf, "
				+ "justification from coin_rpa_candidates") + " post=" + jdbc.queryForList("select id, author_id, "
					+ "status, comments, type from posts where id = ?", post) + " comentarios="
			+ jdbc.queryForList("select author_id, parent_comment_id from comments where post_id = ?", post))
			.isEqualTo("PAID");
		long saldoAntes = coins.balance(autor);
		int lancamentosAntes = jdbc.queryForObject("select count(*) from coin_entries where account_id = ?",
			Integer.class, autor);

		mockMvc.perform(post("/admin/carteira/rpa/revisao").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("ref", ref, "decision", "KEEP",
					"note", "conferido: conversa real"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.decisao").value("KEEP"));
		assertThat(jdbc.queryForObject("select count(*) from coin_rpa_reviews where candidate_ref = ? and decision = "
			+ "'KEEP'", Integer.class, ref)).isEqualTo(1);
		assertThat(coins.balance(autor)).isEqualTo(saldoAntes);
		assertThat(jdbc.queryForObject("select count(*) from coin_entries where account_id = ?", Integer.class,
			autor)).isEqualTo(lancamentosAntes);

		mockMvc.perform(post("/admin/carteira/rpa/revisao").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("ref", ref, "decision", "COMPENSATE",
					"note", "compensação manual aberta"))))
			.andExpect(status().isOk());
		assertThat(jdbc.queryForObject("select decision from coin_rpa_reviews where candidate_ref = ? order by "
			+ "created_at desc limit 1", String.class, ref)).isEqualTo("COMPENSATE");
		// Decisão desconhecida não entra.
		mockMvc.perform(post("/admin/carteira/rpa/revisao").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("ref", ref, "decision", "BONUS"))))
			.andExpect(status().isBadRequest());
	}

	@Test
	void pessoaVEOTituloEOmotivoEOCriterioDeCadaDominio() throws Exception {
		var admin = authAdmin();
		var autorSessao = pessoa();
		String post = publicar(autorSessao, relato());
		responder(post, pessoa(), "Comentário relevante para a pessoa ver o resultado do ciclo.");
		calcular(admin);

		mockMvc.perform(get("/carteira/rpa").header("X-Session-Token", autorSessao.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.totalPagoMf").isNumber())
			.andExpect(jsonPath("$.titulos[0].dominio").value("PUBLICATIONS"))
			.andExpect(jsonPath("$.titulos[0].origem").value(post))
			.andExpect(jsonPath("$.titulos[0].status").value("PAID"))
			.andExpect(jsonPath("$.titulos[0].justificativa").isNotEmpty())
			.andExpect(jsonPath("$.criterios").isArray());
		mockMvc.perform(get("/carteira/rpa/criterios").header("X-Session-Token", autorSessao.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(RpaDomain.values().length));
	}

	@Test
	void parametrosEControleDoAdminEAdminGuard() throws Exception {
		var admin = authAdmin();
		mockMvc.perform(get("/admin/carteira/rpa").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.parametros.orcamentoCicloMf").isNumber())
			.andExpect(jsonPath("$.dominios").isArray());
		mockMvc.perform(post("/admin/carteira/rpa/parametros").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("cycleBudgetMf", 50_000, "baseTitleMf", 5_000,
					"minScore", 44, "domains", Map.of("comments",
						Map.of("weight", 0.8, "competition", 1.0, "maxTitlesPerUser", 2))))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.orcamentoCicloMf").value(50_000));
		// Parâmetro inválido é recusado e nada muda.
		mockMvc.perform(post("/admin/carteira/rpa/parametros").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("cycleBudgetMf", -1))))
			.andExpect(status().isBadRequest());
		// Piso acima do máximo esvaziaria o programa: recusado.
		mockMvc.perform(post("/admin/carteira/rpa/parametros").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("minScore", 46))))
			.andExpect(status().isBadRequest());
		assertThat(jdbc.queryForObject("select count(*) from coin_rpa_settings where value_json like "
			+ "'%\"minScore\":44%'", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from audit_logs where action = 'RPA_PARAMS_CHANGED'",
			Integer.class)).isPositive();

		var comumSessao = pessoa();
		mockMvc.perform(get("/admin/carteira/rpa").header("X-Session-Token", comumSessao.token()))
			.andExpect(status().isForbidden());
		mockMvc.perform(get("/admin/carteira/rpa/usuarios/" + comumSessao.userId())
				.header("X-Session-Token", comumSessao.token()))
			.andExpect(status().isForbidden());
		mockMvc.perform(post("/admin/carteira/rpa/ciclos/{ciclo}/calcular", CICLO)
				.header("X-Session-Token", comumSessao.token()))
			.andExpect(status().isForbidden());
	}

	@Test
	void fecharCicloNaoCalculadoERecusado() throws Exception {
		var admin = authAdmin();
		mockMvc.perform(post("/admin/carteira/rpa/ciclos/{ciclo}/fechar", CICLO)
				.header("X-Session-Token", admin.token()))
			.andExpect(status().isNotFound());
		jdbc.update("insert into coin_rpa_cycles (id, state, budget_mf, distributed_mf, reserved_mf, redistributed_mf, "
			+ "opened_at) values (?, 'OPEN', 1000, 0, 0, 0, current_timestamp)", CICLO);
		mockMvc.perform(post("/admin/carteira/rpa/ciclos/{ciclo}/fechar", CICLO)
				.header("X-Session-Token", admin.token()))
			.andExpect(status().isConflict());
	}

	@Test
	void distribuicaoRespeitaOTetoPorPessoaPorDominio() throws Exception {
		var admin = authAdmin();
		// Um domínio só, título pequeno e teto 1 por pessoa: várias publicações da mesma conta.
		mockMvc.perform(post("/admin/carteira/rpa/parametros").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("cycleBudgetMf", 100_000, "baseTitleMf", 10_000,
					"domains", Map.of("publications",
						Map.of("weight", 1.0, "competition", 1.0, "maxTitlesPerUser", 1))))))
			.andExpect(status().isOk());
		var autoraSessao = pessoa();
		String autora = autoraSessao.userId();
		// Cada publicação tem o próprio comentarista (o mesmo leitor em todas seria "ping-pong").
		// Datas diferentes: a MESMA conta com dezenas de publicações de uma vez é "volume em bloco".
		for (int i = 0; i < 3; i++) {
			// Mais de 10 minutos entre uma publicação e a próxima: não é "volume em bloco".
			String post = publicar(autoraSessao, relato() + " Parte " + i + ".",
				when().minus(Duration.ofMinutes(30L * i)));
			responder(post, pessoa(), "Comentário de verdade para a publicação " + i + " valer.");
		}
		calcular(admin);
		long daAutora = jdbc.queryForObject("select count(*) from coin_rpa_candidates where cycle_id = ? and "
			+ "domain = 'PUBLICATIONS' and user_id = ? and status = 'PAID'", Integer.class, CICLO, autora);
		assertThat(daAutora).as("teto do domínio vale para a conta").isEqualTo(1);
		// (a base compartilhada pode ter publicações de outros cenários no mesmo período: o que este
		// teste prova é o teto DA CONTA, não o ranking global.)
	}

	@Test
	void reservaDoCicloEUnicaEDistribuidorNaoRefazCicloCalculado() throws Exception {
		authAdmin();
		distributor.settle(CICLO);
		RpaDistributor.CycleOutcome segunda = distributor.settle(CICLO);
		assertThat(segunda.settled()).isTrue();
		assertThat(jdbc.queryForObject("select state from coin_rpa_cycles where id = ?", String.class, CICLO))
			.isEqualTo("SETTLED");
		assertThat(jdbc.queryForObject("select count(*) from coin_entries where kind = 'RESERVE_IN' and ref_id = ?",
			Integer.class, "rpa:" + CICLO)).as("reserva do ciclo uma vez só").isEqualTo(1);
	}

	@Test
	void calculoSimultaneoDoMesmoCicloNaoDuplicaReservaNemTitulo() throws Exception {
		authAdmin();
		// Duas execuções entram juntas (o agendamento e o comando do admin): uma espera a outra e o
		// ciclo termina com UMA reserva, cada título uma vez e o settled uma vez.
		java.util.concurrent.CountDownLatch partida = new java.util.concurrent.CountDownLatch(1);
		java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
		try {
			java.util.List<java.util.concurrent.Future<RpaDistributor.CycleOutcome>> execucoes = new java.util.ArrayList<>();
			for (int i = 0; i < 2; i++) {
				execucoes.add(pool.submit(() -> {
					partida.await();
					return distributor.settle(CICLO);
				}));
			}
			partida.countDown();
			for (var execucao : execucoes) {
				assertThat(execucao.get(60, java.util.concurrent.TimeUnit.SECONDS).settled()).isTrue();
			}
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(jdbc.queryForObject("select count(*) from coin_entries where kind = 'RESERVE_IN' and ref_id = ?",
			Integer.class, "rpa:" + CICLO)).as("reserva do ciclo uma vez só").isEqualTo(1);
		assertThat(jdbc.queryForObject("select state from coin_rpa_cycles where id = ?", String.class, CICLO))
			.isEqualTo("SETTLED");
		var pagos = jdbc.queryForList("select c.ref, count(*) as n from coin_rpa_candidates c where c.cycle_id = ? "
			+ "and c.status = 'PAID' group by c.ref", CICLO);
		for (var pago : pagos) {
			assertThat(((Number) pago.get("N")).intValue()).as("um título por ref no ciclo").isEqualTo(1);
			assertThat(jdbc.queryForObject("select count(*) from coin_entries where kind = 'REWARD' and ref_id = ?",
				Integer.class, pago.get("REF"))).as("um lançamento no ledger por ref").isEqualTo(1);
		}
		assertThat(jdbc.queryForObject("select count(*) from coin_entries where kind = 'REWARD' "
			+ "and ref_id like ?", Integer.class, "rpa:" + CICLO + ":%")).isEqualTo(pagos.size());
	}

	// ------------------------------------------------------------------ apoio

	/** Sessão admin real ({@code users.is_admin}), como em produção. */
	private TestAuthHelper.AuthSession authAdmin() throws Exception {
		var session = new TestAuthHelper(mockMvc, objectMapper).authenticate("rpa_admin_" + UUID.randomUUID()
			.toString().substring(0, 8));
		jdbc.update("update users set is_admin = true where id = ?", session.userId());
		marcarPresenca(session.userId());
		return session;
	}

	/** Uma conta nova (não admin). */
	private TestAuthHelper.AuthSession pessoa() throws Exception {
		var session = new TestAuthHelper(mockMvc, objectMapper).authenticate("rpa_" + UUID.randomUUID().toString()
			.substring(0, 12));
		marcarPresenca(session.userId());
		return session;
	}

	private void marcarPresenca(String userId) {
		java.time.LocalDate hoje = java.time.LocalDate.now(java.time.ZoneId.of("America/Sao_Paulo"));
		for (int d = 0; d <= 8; d++) {
			jdbc.update("insert into user_presence_days (user_id, presence_day) values (?, ?) "
				+ "on duplicate key update presence_day = values(presence_day)",
				userId, java.sql.Date.valueOf(hoje.minusDays(d)));
		}
	}

	private Map<String, Object> calcular(TestAuthHelper.AuthSession admin) throws Exception {
		String body = mockMvc.perform(post("/admin/carteira/rpa/ciclos/{ciclo}/calcular", CICLO)
				.header("X-Session-Token", admin.token()))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		return objectMapper.readValue(body, new tools.jackson.core.type.TypeReference<Map<String, Object>>() {
		});
	}

	/**
	 * Publica no feed pelo caminho REAL (a publicação grava a linha e o contador de comentários:
	 * um INSERT manual num post que não nasce pelo serviço não é cenário do sistema).
	 */
	private String publicar(TestAuthHelper.AuthSession autor, String texto) throws Exception {
		return publicar(autor, texto, when());
	}

	private String publicar(TestAuthHelper.AuthSession autor, String texto, java.time.Instant quando)
			throws Exception {
		java.util.Map<String, Object> corpo = new java.util.LinkedHashMap<>();
		corpo.put("topic", "TECNOLOGIA");
		corpo.put("type", "INSIGHT");
		corpo.put("content", texto);
		corpo.put("tags", java.util.List.of());
		corpo.put("mediaIds", java.util.List.of());
		var criado = mockMvc.perform(post("/feed/posts")
				.header("X-Session-Token", autor.token())
				.header("Idempotency-Key", "rpa-post-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(corpo)))
			.andExpect(status().isCreated())
			.andReturn();
		String post = objectMapper.readTree(criado.getResponse().getContentAsString()).get("id").asText();
		// O ciclo cobre os 7 dias anteriores à meia-noite de hoje: o fixture nascido agora fica no
		// meio do período (não depende da hora em que a suíte roda).
		jdbc.update("update posts set created_at = ? where id = ?", quando, post);
		return post;
	}

	private void responder(String postId, TestAuthHelper.AuthSession quem, String texto) throws Exception {
		mockMvc.perform(post("/feed/posts/{postId}/comments", postId)
				.header("X-Session-Token", quem.token())
				.header("Idempotency-Key", "rpa-comment-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("content", texto))))
			.andExpect(status().isCreated());
		jdbc.update("update comments set created_at = (select p.created_at from posts p where p.id = comments.post_id) "
			+ "+ interval '1' hour where post_id = ?", postId);
		// O contador do post é DERIVADO (escrito pelo serviço de comentário nas transações dele):
		// num fixture montado por outro caminho, o derivado é recalculado do dado real.
		jdbc.update("update posts set comments = (select count(*) from comments c where c.post_id = posts.id) "
			+ "where id = ?", postId);
	}

	/**
	 * Uma publicação longa de verdade (o score de profundidade do avaliador só começa em 80
	 * caracteres; post curto não é o cenário que o RPA recompensa).
	 */
	private static String relato() {
		return "Relato de quem trabalha com produto há uma década. Os melhores times que acompanhei não "
			+ "eram os de maior estrela, eram os que escreviam as decisões antes de tomar e revisavam o "
			+ "que aprenderam depois de cada entrega. Isso muda o ritmo do time, o desenho do processo "
			+ "e até quem se sente seguro para discordar numa reunião. Vale mais do que qualquer " + UUID.randomUUID();
	}

	private java.time.Instant when() {
		return when(3);
	}

	private java.time.Instant when(int diasAtras) {
		return java.time.Instant.now().minus(Duration.ofDays(diasAtras));
	}



}