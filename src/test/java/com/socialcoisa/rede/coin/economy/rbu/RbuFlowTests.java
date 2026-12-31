package com.socialcoisa.rede.coin.economy.rbu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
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
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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

	/**
	 * O cálculo dinâmico, com fonte CONTROLADA: a base H2 é compartilhada (a tesouraria não tem o
	 * gênese inteiro e as contas dos outros testes variam) e o teste precisa do lastro e da cotação
	 * que ele mesmo definiu. O limite de variação sai por {@code @DynamicPropertySource}; o resto da
	 * fórmula (faixa, horizonte, reserva) é o padrão.
	 */
	private static final java.util.concurrent.atomic.AtomicLong COFRE = new java.util.concurrent.atomic.AtomicLong();

	private long cotacaoMicros = RbuValueCalculator.REFERENCE_MICROS;

	/**
	 * Cada dia pago deixa uma revisão: o limite de variação do cálculo (−/+) é contra o valor
	 * ANTERIOR, e um teste não pode começar do valor que o anterior deixou. Sem limite de variação
	 * aqui, o valor de cada teste sai só do cofre e da cotação que ele mesmo controla.
	 */
	private static final RbuParams SEM_LIMITE = new RbuParams(true, 1_000L, 10_000_000L, 365, 10, 100);

	@DynamicPropertySource
	static void calculoDoTeste(DynamicPropertyRegistry registry) {
		// A suíte não é um ambiente real: a base é compartilhada e o cálculo dinâmico tem que rodar
		// sem o relógio de agendamento do Spring. Sem limite de variação (o valor venha do lastro).
		registry.add("spring.task.scheduling.enabled", () -> "false");
		registry.add("rede.coin.rbu.dynamic.max-change-pct", () -> 100);
	}

	@BeforeEach
	void fonteDoCalculo() {
		distributor.useParams(SEM_LIMITE);
		COFRE.set(fais(20_000_000));
		cotacaoMicros = RbuValueCalculator.REFERENCE_MICROS;
		distributor.useInputs(new RbuDistributor.DynamicInputs() {
			@Override
			public long treasuryMf() {
				return COFRE.get();
			}

			@Override
			public long rbuReserveMf() {
				return distributor.reserveBalance();
			}

			@Override
			public long rateMicros() {
				return cotacaoMicros;
			}
		});
	}

	@AfterEach
	void voltaAoMundoReal() {
		distributor.useInputs(null);
		distributor.useParams(null);
	}

	@BeforeEach
	@AfterEach
	void limpaRbu() {
		jdbc.update("delete from coin_entries where ref_id like 'rbu:%' or kind in ('RESERVE_IN', 'RESERVE_OUT') "
			+ "or ref_id like 'reserva-tesouraria:rbu:%' or ref_id like 'liberacao-tesouraria:rbu-%'");
		jdbc.update("delete from coin_rbu_credits");
		jdbc.update("delete from coin_rbu_cycles");
		jdbc.update("delete from coin_rbu_policy");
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
		Callable<Object> corrida = () -> {
			largada.await();
			try {
				return distributor.closeDay(dia);
			}
			catch (RuntimeException perdeu) {
				return perdeu;
			}
		};
		Future<Object> primeira = pool.submit(corrida);
		Future<Object> segunda = pool.submit(corrida);
		largada.countDown();
		// As duas disputam a reserva (lock otimista da conta): uma paga, a outra PODE terminar com
		// lock otimista em vez de devolver o desfecho. A prova é "pagou uma vez", não "as duas voltaram":
		// o resultado de quem perdeu é aceito nas duas formas, e um erro de outra natureza falha.
		for (Future<Object> resultado : List.of(primeira, segunda)) {
			assertThat(resultado.get())
				.as("quem perdeu a corrida devolve o desfecho ou o lock otimista")
				.satisfiesAnyOf(fim -> assertThat(fim).isInstanceOf(RbuDistributor.DayOutcome.class),
					fim -> assertThat(fim).isInstanceOf(ObjectOptimisticLockingFailureException.class));
		}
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
			+ "kind = 'REWARD' and ref_id = ?", Long.class, a.userId(), "rbu:" + a.userId() + ":" + clock.today())).as("ledger = crédito do dia")
			.isEqualTo(jdbc.queryForObject("select amount_mf from coin_rbu_credits where user_id = ? and rbu_day = ?",
				Long.class, a.userId(), clock.today().toString()));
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

	// ------------------------------------------------------------------ valor dinâmico

	@Test
	void valorDiarioSaiDoCofreEDaCotacaoEFicaGravadoNoRecibo() throws Exception {
		var admin = auth();
		var a = authAntiga();
		COFRE.set(fais(100_000_000));
		// A revisão inicial ("rbu_policy_initial") é semeada pelo fechamento quando nenhuma existe, e
		// ela ainda é dinâmica: o cálculo grava a revisão `auto` e o crédito a referencia. Garantir o
		// estado antes também deixa o teste independente do que outro teste deixou na tabela.
		rbu.history();
		closeHoje(admin);
		long valor = valorPago(a.userId(), clock.today());
		// Base da suíte inteira (as outras classes criam contas): o valor é o mesmo da fórmula com
		// essa base, e a revisão gravada é a automática (não a inicial de 3 faíscas).
		String policy = jdbc.queryForObject("select policy_id from coin_rbu_credits where user_id = ? and rbu_day = ?",
			String.class, a.userId(), clock.today().toString());
		assertThat(policy).as("revisão do crédito").isEqualTo(RbuPolicy.AUTO_ID);
		assertThat(valor).isGreaterThan(RbuPolicy.DEFAULT_DAILY_MF);
		Map<String, Object> calculo = distributor.basisOf(rbuStore.history().get(0));
		assertThat(calculo).containsEntry("cofreMf", fais(100_000_000));
		mockMvc.perform(get("/carteira/rbu").header("X-Session-Token", a.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.dinamico").value(true))
			.andExpect(jsonPath("$.valorDiarioMf").isNumber())
			.andExpect(jsonPath("$.lastro.cofreMf").value(fais(100_000_000)));
	}

	@Test
	void diaSemNinguemElegivelFicaPendenteENaoGravaOPiso() {
		// O fechamento direto (o admin da API criar sessão já exceto da suspensão de teste).
		LocalDate dia = clock.today();
		// Ninguém neste dia pode receber: todas as contas da suíte são SUSPENDED. Mas cada uma tem o
		// crédito que o próximo fechamento tentaria pagar — sem tirá-lo, a base não é vazia.
		jdbc.update("delete from coin_rbu_credits where rbu_day = ?", dia.toString());
		List<String> contas = jdbc.queryForList("select id from users", String.class);
		contas.forEach(conta -> jdbc.update("insert into user_sanctions (id, user_id, report_id, type, reason, status, "
			+ "created_at) values (?, ?, null, 'SUSPENDED', 'teste RBU', 'ACTIVE', current_timestamp)",
			"san_" + System.nanoTime(), conta));
		try {
			// A revisão vigente é a inicial (3 faíscas, dinâmica) antes do fechamento.
			assertThat(rbuStore.currentPolicy(clock.now()).id()).isEqualTo(RbuPolicy.INITIAL_ID);
			RbuDistributor.DayOutcome resultado = distributor.closeDay(dia);
			assertThat(resultado.state()).as("sem base elegível o dia não fecha como pago")
				.isEqualTo(RbuCycle.State.INSUFFICIENT);
			assertThat(resultado.paid()).isZero();
			assertThat(jdbc.queryForObject("select message from coin_rbu_cycles where rbu_day = ?", String.class,
				dia.toString())).contains("Sem base elegível");
			assertThat(rbuStore.history()).as("a revisão automática não grava o piso").noneMatch(RbuPolicy::automatic);
			assertThat(rbuStore.currentPolicy(clock.now()).id()).as("a vigente continua a mesma")
				.isEqualTo(RbuPolicy.INITIAL_ID);
		}
		finally {
			contas.forEach(conta -> jdbc.update("delete from user_sanctions where user_id = ? and reason = 'teste RBU'",
				conta));
		}
		// Com base de volta, o mesmo dia fecha (o INSUFFICIENT não trava a recuperação).
		contaAntiga();
		assertThat(distributor.closeDay(dia).state()).isEqualTo(RbuCycle.State.DONE);
	}

	/** Uma conta elegível sem passar pela sessão (o admin da API criaria login com suspensão de teste em vigor). */
	private void contaAntiga() {
		String id = "rbu_" + System.nanoTime();
		Instant quando = clock.startOfDay(clock.today().minusDays(10));
		jdbc.update("insert into users (id, username, name, email, open_to_work, is_mentor, created_at, updated_at) "
			+ "values (?, ?, ?, ?, false, false, ?, ?)", id, id, id, id + "@teste.local", quando, quando);
		jdbc.update("insert into user_presence_days (user_id, presence_day) values (?, ?) "
			+ "on duplicate key update presence_day = values(presence_day)", id, java.sql.Date.valueOf(clock.today()));
	}

	/**
	 * O relógio de São Paulo com a fração no último microssegundo do segundo: as colunas
	 * `effective_at`/`created_at` são timestamp com precisão de segundo (MariaDB) e o instante
	 * ARREDONDA — a releitura "do vigente para agora" parecia a revisão anterior. A revisão gravada
	 * é a que vale, sem depender desse arredondamento.
	 */
	private java.time.Clock clockStarred(Instant when) {
		long micros = when.getEpochSecond() * 1_000_000L + 999_999L;
		return java.time.Clock.fixed(Instant.ofEpochSecond(micros / 1_000_000L, 999_999_000L),
			PlatformClock.ZONE);
	}

	@Test
	void aRevisaoGravadaEADevolvidaMesmoQuandoOInstanteArredonda() {
		java.time.Clock estrelado = clockStarred(clock.now());
		Instant agora = estrelado.instant();
		RbuStore noInstanteEstrelado = new RbuStore(jdbc, estrelado, RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF, 2);
		RbuValueCalculator.Basis basis = RbuValueCalculator.calculate(new RbuValueCalculator.Inputs(
			fais(100_000_000), 0, 100, RbuValueCalculator.REFERENCE_MICROS), 0, SEM_LIMITE);
		RbuPolicy gravada = noInstanteEstrelado.saveAuto(basis, RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF,
			clock.startOfDay(clock.today()), agora);
		assertThat(gravada.id()).as("a devolvida é a recém-gravada, não a que arredondou para cima")
			.isEqualTo(RbuPolicy.AUTO_ID);
		assertThat(gravada.revision()).isEqualTo(noInstanteEstrelado.history().get(0).revision());
		assertThat(gravada.dailyMf()).as("o valor é o do cálculo").isEqualTo(basis.dailyMf());
		assertThat(gravada.effectiveAt()).isEqualTo(agora);
		// E fica no banco como a revisão `auto` (com o valor do cálculo, não o anterior).
		RbuPolicy noBanco = rbuStore.history().get(0);
		assertThat(noBanco.id()).isEqualTo(RbuPolicy.AUTO_ID);
		assertThat(noBanco.dailyMf()).isEqualTo(basis.dailyMf());
	}

	@Test
	void faiscaMaisCaraPagaMenosFaiscasEFaiscaMaisBarataPagaMais() {
		// Sem limite de variação neste teste: o valor anterior não desloca o reajuste da cotação.
		RbuParams livre = new RbuParams(true, 1_000L, 10_000_000L, 365, 10, 100);
		long referencia = RbuValueCalculator.calculate(new RbuValueCalculator.Inputs(fais(100_000_000), 0, 100,
			RbuValueCalculator.REFERENCE_MICROS), 0, livre).dailyMf();
		// Faísca valendo o dobro: metade das faíscas pelo mesmo direito.
		RbuValueCalculator.Basis caro = RbuValueCalculator.calculate(new RbuValueCalculator.Inputs(
			fais(100_000_000), 0, 100, RbuValueCalculator.REFERENCE_MICROS * 2), referencia, livre);
		assertThat(caro.dailyMf()).as("faísca valendo o dobro: metade das faíscas").isEqualTo(referencia / 2);
		assertThat(caro.trend()).isEqualTo(RbuValueCalculator.Basis.Trend.MAIS_VALIOSA);
		// Faísca valendo a metade: o dobro das faíscas (a cotação de referência limita o multiplicador).
		RbuValueCalculator.Basis barato = RbuValueCalculator.calculate(new RbuValueCalculator.Inputs(
			fais(100_000_000), 0, 100, RbuValueCalculator.REFERENCE_MICROS / 2), referencia, livre);
		assertThat(barato.dailyMf()).isEqualTo(referencia * 2);
		assertThat(barato.trend()).isEqualTo(RbuValueCalculator.Basis.Trend.MENOS_VALIOSA);
	}

	@Test
	void revisaoManualVenceOCalculoAteOAdminDevolverOControle() throws Exception {
		var admin = auth();
		var a = authAntiga();
		// Valor manual de 7 faíscas: o fechamento usa o do admin, não o cálculo.
		mockMvc.perform(post("/admin/carteira/rbu/politica").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("dailyMf", 7_000, "note", "piloto"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.origem").value("manual"));
		closeHoje(admin);
		assertThat(valorPago(a.userId(), clock.today())).isEqualTo(7_000);
		// Recalcular com valor manual em vigor não rouba o controle.
		mockMvc.perform(post("/admin/carteira/rbu/recalcular").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.valorDiarioMf").value(7_000));
		// Devolver ao cálculo (sem dailyMf): volta ao lastro/cotação.
		mockMvc.perform(post("/admin/carteira/rbu/politica").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("note", "volta ao cálculo"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.origem").value("dinamico"));
		closeHoje(admin);
		assertThat(((Number) rbu.history().get(0).get("valorDiarioMf")).longValue())
			.as("o dia seguinte volta ao cálculo, não ao manual").isNotEqualTo(7_000)
			.isGreaterThan(RbuPolicy.DEFAULT_DAILY_MF);
	}

	@Test
	void oValorVigenteRecalculadoOntemLimitaOCalculoDeHoje() throws Exception {
		// Faixa de ±50% (o padrão de produção): o cálculo parte do valor vigente, não de zero.
		distributor.useParams(new RbuParams(true, 1_000L, 10_000_000L, 365, 10, 50));
		var admin = auth();
		var a = authAntiga();
		LocalDate hoje = clock.today();
		// Um valor vigente de 20 faíscas, publicado como revisão dinâmica ontem: o valor de hoje não
		// sai da faixa [10, 30 faíscas] — ele parte do valor que vigora, não de zero.
		Instant ontem20 = clock.startOfDay(hoje.minusDays(1)).plusSeconds(10);
		new RbuStore(jdbc, java.time.Clock.fixed(ontem20, PlatformClock.ZONE), RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF, 2)
			.publishNew(new RbuPolicy(RbuPolicy.AUTO_ID, 20_000, RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF, 0, "ontem",
				"calculo-automatico", ontem20, ontem20, "auto", null));
		closeHoje(admin);
		assertThat(valorPago(a.userId(), hoje)).as("faixa de ±50% do valor vigente").isBetween(20_000L, 30_000L);
	}

	@Test
	void recuperarUmDiaNaoRecalculaNemMudaOValorQueJaPlanejou() throws Exception {
		var admin = auth();
		var a = authAntiga();
		closeHoje(admin);
		long valor = valorPago(a.userId(), clock.today());
		long revisoes = jdbc.queryForObject("select count(*) from coin_rbu_policy", Long.class);
		// O cofre muda, mas o dia planejado/pago não muda de valor: rodar de novo não paga de novo.
		COFRE.set(fais(1));
		closeHoje(admin);
		assertThat(valorPago(a.userId(), clock.today())).isEqualTo(valor);
		assertThat(creditos(a.userId(), clock.today())).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from coin_rbu_policy", Long.class)).isEqualTo(revisoes);
	}

	@Test
	void conferenciaDoMesBateCreditosComLedger() throws Exception {
		var admin = auth();
		var a = authAntiga();
		closeHoje(admin);
		mockMvc.perform(post("/admin/carteira/rbu/conferir").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.coerente").value(true))
			.andExpect(jsonPath("$.creditos").isNumber())
			.andExpect(jsonPath("$.divergenciaMf").value(0));
		mockMvc.perform(post("/admin/carteira/rbu/conferir").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.coerente").value(true));
		assertThat(jdbc.queryForList("select rbu_day, state from coin_rbu_cycles where rbu_day = ? or rbu_day = ?",
			RbuStore.RECONCILIATION_KEY, clock.today().toString())).as("o dia + uma conferência").hasSize(2);
		assertThat(jdbc.queryForObject("select count(*) from coin_rbu_cycles where rbu_day = ?", Integer.class,
			RbuStore.RECONCILIATION_KEY)).as("a conferência não se acumula").isEqualTo(1);
		Map<String, Object> painel = rbu.dashboard();
		Map<String, Object> conferencia = (Map<String, Object>) painel.get("conferencia");
		assertThat(conferencia.get("coerente")).isEqualTo(true);
		// A conferência não aparece como ciclo de dia nem entra no comprometido do mês.
		assertThat(((List<?>) painel.get("ciclosRecentes")).toString()).doesNotContain(RbuStore.RECONCILIATION_KEY);
		assertThat(creditos(a.userId(), clock.today())).isEqualTo(1);
	}

	@Test
	void conferenciaAcusaDivergenciaSemApagarOLedger() throws Exception {
		var admin = auth();
		var a = authAntiga();
		closeHoje(admin);
		// Um crédito COM recibo e sem lançamento (falha entre um e outro) é divergência.
		jdbc.update("insert into coin_rbu_credits (id, user_id, rbu_day, amount_mf, policy_id, ledger_ref, created_at) "
			+ "values (?, ?, ?, 3000, 'teste', ?, current_timestamp)", "divergente-teste", "fantasma-"
			+ System.nanoTime(), clock.today(), "rbu:fantasma:" + clock.today());
		Map<String, Object> result = rbu.reconcile("teste");
		assertThat(result.get("coerente")).isEqualTo(false);
		assertThat(((Number) result.get("divergenciaMf")).longValue()).isEqualTo(3_000);
		// O lançamento verdadeiro continua lá: conferência não corrige apagando.
		assertThat(lancamentos(a.userId(), "rbu:" + a.userId() + ":" + clock.today())).isEqualTo(1);
	}

	// ------------------------------------------------------------------ apoio

	/**
	 * Tira a revisão que o teste de orçamento publicou. Ela nasce com `effective_at` AGORA (a coluna é
	 * timestamp sem fração, então entre duas revisões do mesmo segundo o "revision desc" não decide) e,
	 * depois que a revisão inicial entrou, ficava vigente como "a mais nova". Deixada para trás, o
	 * próximo teste que fecha o dia falha com INSUFFICIENT — foi o que aconteceu no pedido para a main.
	 */
	private void devolvePoliticaDaSuite() {
		jdbc.update("delete from coin_rbu_policy");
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
		var session = new TestAuthHelper(mockMvc, objectMapper).authenticate("group-admin");
		marcarPresenca(session.userId());
		return session;
	}

	/** Uma conta nova, criada "há 10 dias" (passa a idade mínima do RBU). */
	private TestAuthHelper.AuthSession authAntiga() throws Exception {
		var session = new TestAuthHelper(mockMvc, objectMapper).authenticate("rbu_" + System.nanoTime());
		jdbc.update("update users set created_at = ? where id = ?",
			clock.startOfDay(clock.today().minusDays(10)), session.userId());
		marcarPresenca(session.userId());
		return session;
	}

	/** Marca presença (login) nos últimos 10 dias para os cenários de RBU. */
	private void marcarPresenca(String userId) {
		for (int d = 0; d <= 10; d++) {
			jdbc.update("insert into user_presence_days (user_id, presence_day) values (?, ?) "
				+ "on duplicate key update presence_day = values(presence_day)",
				userId, java.sql.Date.valueOf(clock.today().minusDays(d)));
		}
	}

	private long valorPago(String userId, LocalDate dia) {
		return jdbc.queryForObject("select amount_mf from coin_rbu_credits where user_id = ? and rbu_day = ?",
			Long.class, userId, dia.toString());
	}

	private static long fais(long faiscas) {
		return faiscas * 1_000L;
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