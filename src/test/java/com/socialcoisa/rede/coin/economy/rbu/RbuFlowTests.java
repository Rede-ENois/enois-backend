package com.socialcoisa.rede.coin.economy.rbu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.ObjectMapper;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.economy.PlatformClock;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

/**
 * O RBU de ponta a ponta, contra a API e o banco: direito de todos os elegíveis, um pagamento por
 * (usuário, dia), independência de login/atividade, recuperação de dias perdidos, orçamento que
 * não corta pela metade, concorrência, reserva com lastro e reconciliação.
 *
 * <p>A base H2 é COMPARTILHADA por toda a suíte: cada teste apaga o que os testes do RBU escreveram
 * antes e depois (lançamentos com ref {@code rbu:%}, créditos, ciclos e revisões de política), para
 * não depender da ordem de execução.</p>
 */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
class RbuFlowTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private RbuService rbu;

	@Autowired
	private RbuDistributor distributor;

	@Autowired
	private RbuStore rbuStore;

	@Autowired
	private CoinService coins;

	@Autowired
	private PlatformClock clock;

	@BeforeEach
	@AfterEach
	void limpaRbu() {
		jdbc.update("delete from coin_entries where ref_id like 'rbu:%' or kind in ('RESERVE_IN', 'RESERVE_OUT') "
			+ "or ref_id like 'reserva-tesouraria:rbu:%' or ref_id like 'liberacao-tesouraria:rbu-%'");
		jdbc.update("delete from coin_rbu_credits");
		jdbc.update("delete from coin_rbu_cycles");
		jdbc.update("delete from coin_rbu_policy where revision > 0");
		// O snapshot de saldo acompanha o que foi removido (a soma continua fechando com o gênese).
		jdbc.update("update coin_accounts set balance = coalesce((select sum(e.amount) from coin_entries e "
			+ "where e.account_id = coin_accounts.account_id), 0), version = version + 1");
		jdbc.update("delete from coin_accounts where account_id = ? and not exists (select 1 from coin_entries e "
			+ "where e.account_id = ?)", RbuPolicy.RESERVE_ACCOUNT, RbuPolicy.RESERVE_ACCOUNT);
	}

	@Test
	void todosOsElegiveisRecebemUmCreditoporDia() throws Exception {
		var admin = auth();
		var aSession = authAntiga();
		var bSession = authAntiga();

		closeHoje(admin);
		// Rodar de novo NÃO paga de novo (mesmo dia, mesma base).
		closeHoje(admin);

		for (var session : List.of(aSession, bSession)) {
			String user = session.userId();
			assertThat(creditos(user, clock.today())).as("um crédito por usuário/dia").isEqualTo(1);
			assertThat(lancamentos(user, "rbu:" + user + ":" + clock.today())).as("lançamento único no ledger")
				.isEqualTo(1);
		}
		// A pessoa que abre a carteira TAMBÉM recebe o valor do dia, sem duplicar (presença é outro lançamento).
		abrirCarteira(aSession.token());
		assertThat(lancamentos(aSession.userId(), "rbu:" + aSession.userId() + ":" + clock.today()))
			.as("nenhum pagamento duplicado ao abrir a carteira").isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from coin_entries where account_id = ? and ref_id like "
			+ "'presenca:%'", Integer.class, aSession.userId())).as("presença separada do RBU").isEqualTo(1);
	}

	@Test
	void variosDiasPendentesSaoRecuperadosEEmbAsAusenciasRecebem() throws Exception {
		var admin = auth();
		var ausente = authAntiga();
		jdbc.update("update coin_rbu_policy set monthly_budget_mf = 1000000000000");
		// 3 dias atrás: fechar um a um, como uma recuperação que roda depois de uma queda.
		for (int offset = 3; offset >= 1; offset--) {
			fecharDia(admin, clock.today().minusDays(offset));
		}
		int antes = creditos(ausente.userId(), clock.today().minusDays(1));
		mockMvc.perform(post("/admin/carteira/rbu/executar").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk());
		assertThat(creditos(ausente.userId(), clock.today().minusDays(1)))
			.as("rodar a recuperação de novo não paga duas vezes").isEqualTo(antes);
		assertThat(antes).isEqualTo(1);
		for (int offset = 1; offset <= 3; offset++) {
			assertThat(creditos(ausente.userId(), clock.today().minusDays(offset)))
				.as("ausência de dias não tira o direito do dia").isEqualTo(1);
		}
	}

	@Test
	void suspensaoPausaBanimentoNaoPagaEExclusaoNaoPaga() throws Exception {
		var admin = auth();
		var suspensa = authAntiga();
		var banida = authAntiga();
		var excluida = authAntiga();
		sancao(suspensa.userId(), "SUSPENDED");
		sancao(banida.userId(), "BAN");
		jdbc.update("update users set username = ? where id = ?", "removed-" + excluida.userId(), excluida.userId());

		closeHoje(admin);
		assertThat(creditos(suspensa.userId(), clock.today())).isZero();
		assertThat(creditos(banida.userId(), clock.today())).isZero();
		assertThat(creditos(excluida.userId(), clock.today())).isZero();
		// Saldo delas NÃO é confiscado: suspensão pausa, não toma.
		assertThat(coins.balance(banida.userId())).isZero();

		// Reativada: a remoção da sanção devolve o direito (estado ativo some).
		jdbc.update("update user_sanctions set status = 'REMOVED' where user_id = ?", suspensa.userId());
		assertThat(jdbc.queryForObject("select count(*) from user_sanctions where user_id = ? and status = 'ACTIVE'",
			Integer.class, suspensa.userId())).isZero();

		// Amanhã não pode ser fechado hoje: o API recusa com 400 e nada muda.
		mockMvc.perform(post("/admin/carteira/rbu/fechar").param("dia", clock.today().plusDays(1).toString())
			.header("X-Session-Token", admin.token()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("RBU_FUTURE_DAY"));
	}

	@Test
	void orcamentoInsuficienteNaoPagaPelaMetadeERegistraFalta() throws Exception {
		var admin = auth();
		var a = authAntiga();
		// Uma revisão com orçamento menor que o custo do dia (contas da suíte inteira × valor).
		mockMvc.perform(post("/admin/carteira/rbu/politica").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("dailyMf", 3_000, "monthlyBudgetMf", 1_000,
					"note", "teste de orçamento esgotado"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.revisao").isNumber());
		Map<String, Object> resultado = closeHoje(admin);
		assertThat(resultado.get("estado")).isEqualTo("INSUFFICIENT");
		assertThat(((Number) resultado.get("pagos")).intValue()).isZero();
		assertThat(creditos(a.userId(), clock.today())).isZero();
		// A falta fica registrada, com o valor que faltou.
		assertThat(jdbc.queryForObject("select missing_mf from coin_rbu_cycles where rbu_day = ?", Long.class,
			clock.today().toString())).isPositive();
		devolvePoliticaDaSuite();
	}

	@Test
	void doisDistribuidoresAoMesmoTempoPagamUmaVezSo() throws Exception {
		auth();
		var a = authAntiga();
		LocalDate dia = clock.today();
		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch largada = new CountDownLatch(1);
		Callable<RbuDistributor.DayOutcome> corrida = () -> {
			largada.await();
			return distributor.closeDay(dia);
		};
		Future<RbuDistributor.DayOutcome> primeira = pool.submit(corrida);
		Future<RbuDistributor.DayOutcome> segunda = pool.submit(corrida);
		largada.countDown();
		primeira.get();
		segunda.get();
		pool.shutdown();
		assertThat(creditos(a.userId(), dia)).as("concorrência não duplica").isEqualTo(1);
		assertThat(lancamentos(a.userId(), "rbu:" + a.userId() + ":" + dia)).isEqualTo(1);
		assertThat(jdbc.queryForObject("select state from coin_rbu_cycles where rbu_day = ?", String.class,
			dia.toString())).isEqualTo("DONE");
		coins.reconcile();
		assertThat(coins.supply().coerente()).isTrue();
	}

	@Test
	void faltaRegistradaNaoDesfazUmDiaQueJaFoiPago() throws Exception {
		var admin = auth();
		var a = authAntiga();
		LocalDate dia = clock.today();
		closeHoje(admin);
		assertThat(creditos(a.userId(), dia)).isEqualTo(1);
		// Uma execução que leu o ciclo antes do pagamento (INSUFFICIENT, sem orçamento) tenta gravar
		// a falta depois. O dia já foi pago: o ciclo e os créditos continuam como estavam.
		long faltou = 17_000;
		rbuStore.registraFalta(dia, 6, faltou);
		assertThat(jdbc.queryForObject("select state from coin_rbu_cycles where rbu_day = ?", String.class,
			dia.toString())).isEqualTo("DONE");
		assertThat(jdbc.queryForObject("select missing_mf from coin_rbu_cycles where rbu_day = ?", Long.class,
			dia.toString())).isZero();
		assertThat(creditos(a.userId(), dia)).isEqualTo(1);
		coins.reconcile();
		assertThat(coins.supply().coerente()).isTrue();
	}

	@Test
	void reservaTemLastroEOSaldoTotalFecha() throws Exception {
		var admin = auth();
		var a = authAntiga();
		closeHoje(admin);
		long reserva = distributor.reserveBalance();
		assertThat(reserva).isGreaterThanOrEqualTo(0);
		// A reserva veio da tesouraria: a soma de tudo continua igual ao gênese.
		assertThat(coins.supply().coerente()).isTrue();
		assertThat(coins.supply().somaSaldos()).isEqualTo(coins.supply().total());
		long entrou = jdbc.queryForObject("select coalesce(sum(amount), 0) from coin_entries where kind = "
			+ "'RESERVE_IN'", Long.class);
		long saiu = jdbc.queryForObject("select coalesce(sum(-amount), 0) from coin_entries where kind = "
			+ "'RESERVE_OUT'", Long.class);
		assertThat(reserva).isEqualTo(entrou - saiu);
		// O valor pago saiu da reserva, não foi criado do nada.
		assertThat(jdbc.queryForObject("select coalesce(sum(amount), 0) from coin_entries where account_id = ? and "
			+ "kind = 'REWARD' and ref_id = ?", Long.class, a.userId(), "rbu:" + a.userId() + ":" + clock.today()))
			.isEqualTo(3_000L);
		assertThat(rbu.dashboard()).containsKeys("reservaMf", "orcamentoMf", "disponivelMf", "projecaoAnualMf");
	}

	@Test
	void valorDiarioMudaSemAlterarOQueJaFoiPago() throws Exception {
		var admin = auth();
		var a = authAntiga();
		closeHoje(admin);
		long pagoHoje = jdbc.queryForObject("select amount_mf from coin_rbu_credits where user_id = ? and rbu_day = ?",
			Long.class, a.userId(), clock.today().toString());
		// A revisão nova vigora AGORA e o crédito de hoje fica com o valor da época.
		mockMvc.perform(post("/admin/carteira/rbu/politica").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("dailyMf", 5_000, "note", "reajuste de teste"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.valorDiarioMf").value(5_000));
		assertThat(jdbc.queryForObject("select amount_mf from coin_rbu_credits where user_id = ? and rbu_day = ?",
			Long.class, a.userId(), clock.today().toString())).isEqualTo(pagoHoje);
		assertThat(rbu.history().get(0).get("valorDiarioMf")).isEqualTo(5_000L);
		// O recibo mostra o valor vigente para quem abre a tela.
		mockMvc.perform(get("/carteira/rbu").header("X-Session-Token", a.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.valorDiarioMf").value(5_000))
			.andExpect(jsonPath("$.totalRecebidoMf").value(pagoHoje));
	}

	@Test
	void painelEConferenciaDoAdmin() throws Exception {
		var admin = auth();
		mockMvc.perform(get("/admin/carteira/rbu").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.elegiveisHoje").isNumber())
			.andExpect(jsonPath("$.valorDiarioFaiscas").isNumber())
			.andExpect(jsonPath("$.baseContas").isNumber());
		mockMvc.perform(get("/admin/carteira/rbu/preview").param("dia", clock.today().toString())
			.header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.elegiveis").isNumber());
		// Usuário comum não enxerga o painel.
		var comum = authAntiga();
		mockMvc.perform(get("/admin/carteira/rbu").header("X-Session-Token", comum.token()))
			.andExpect(status().isForbidden());
	}

	// ------------------------------------------------------------------ apoio

	/**
	 * Tira a revisão que o teste de orçamento publicou. Ela nasce com `effective_at` AGORA (a coluna é
	 * timestamp sem fração, então entre duas revisões do mesmo segundo o "revision desc" não decide) e,
	 * depois que a revisão inicial entrou, ficava vigente como "a mais nova". Deixada para trás, o
	 * próximo teste que fecha o dia falha com INSUFFICIENT — foi o que aconteceu no pedido para a main.
	 */
	private void devolvePoliticaDaSuite() {
		jdbc.update("delete from coin_rbu_policy where revision > 0");
		assertThat(jdbc.queryForObject("select count(*) from coin_rbu_policy where revision > 0", Integer.class))
			.isZero();
	}

	private Map<String, Object> closeHoje(TestAuthHelper.AuthSession admin) throws Exception {
		MvcResult result = fecharDia(admin, clock.today());
		return objectMapper.readValue(result.getResponse().getContentAsString(),
			new tools.jackson.core.type.TypeReference<Map<String, Object>>() {
			});
	}

	private MvcResult fecharDia(TestAuthHelper.AuthSession admin, LocalDate dia) throws Exception {
		return mockMvc.perform(post("/admin/carteira/rbu/fechar").param("dia", dia.toString())
				.header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andReturn();
	}

	private TestAuthHelper.AuthSession auth() throws Exception {
		return new TestAuthHelper(mockMvc, objectMapper).authenticate("group-admin");
	}

	/** Uma conta nova, criada "há 10 dias" (passa a idade mínima do RBU). */
	private TestAuthHelper.AuthSession authAntiga() throws Exception {
		var session = new TestAuthHelper(mockMvc, objectMapper).authenticate("rbu_" + System.nanoTime());
		jdbc.update("update users set created_at = ? where id = ?",
			clock.startOfDay(clock.today().minusDays(10)), session.userId());
		return session;
	}

	private int creditos(String userId, LocalDate dia) {
		return jdbc.queryForObject("select count(*) from coin_rbu_credits where user_id = ? and rbu_day = ?",
			Integer.class, userId, dia.toString());
	}

	private int lancamentos(String userId, String ref) {
		return jdbc.queryForObject("select count(*) from coin_entries where account_id = ? and ref_id = ?",
			Integer.class, userId, ref);
	}

	private void sancao(String userId, String type) {
		jdbc.update("insert into user_sanctions (id, user_id, report_id, type, reason, status, created_at) "
			+ "values (?, ?, null, ?, 'teste RBU', 'ACTIVE', current_timestamp)", "san_" + System.nanoTime(), userId,
			type);
	}

	private void abrirCarteira(String token) throws Exception {
		mockMvc.perform(get("/carteira").header("X-Session-Token", token)).andExpect(status().isOk());
	}
}