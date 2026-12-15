package com.socialcoisa.rede.coin.economy.fee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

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
import java.util.UUID;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.ObjectMapper;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.economy.PlatformClock;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

/**
 * A taxa de 2% de ponta a ponta, contra a API e o banco: franquia mensal acumulada, gorjeta
 * isenta, arredondamento em faíscas inteiras, concorrência, retry idempotente, reversão e a
 * integridade saldo × ledger × cofre.
 *
 * <p>A base H2 é COMPARTILHADA pela suíte: cada teste começa e termina com a franquia dele
 * zerada e com os lançamentos da taxa desta classe removidos (os saldos são reconstruídos a
 * partir do ledger, então nada fica desalinhado).</p>
 */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
class FeeFlowTests {

	private static final String TREASURY = "coin_tesouraria";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private CoinService coins;

	@Autowired
	private PlatformClock clock;

	@Autowired
	private PlatformTransactionManager transactions;

	private TransactionTemplate tx;

	@BeforeEach
	@AfterEach
	void limpaTaxa() {
		if (tx == null) {
			tx = new TransactionTemplate(transactions);
		}
		jdbc.update("delete from coin_fee_events where ref like 'p2p_%'");
		// A franquia de cada pessoa é dela: os lançamentos desta classe no ledger são identificados
		// pelo FEE_OUT (não pelo ref, porque a transferência isenta não tem ref de taxa).
		jdbc.update("delete from coin_fee_franchise where payer_id in (select account_id from coin_entries "
			+ "where kind = 'FEE_OUT')");
		jdbc.update("delete from coin_entries where kind in ('FEE_OUT', 'FEE_IN') and ref_id like 'p2p_%'");
		// Reversões desta classe: o estorno referencia a transferência original (`p2p_…`). O `or`
		// tem de ficar DENTRO dos parênteses: solto, ele apagava as reversões de qualquer outra
		// classe que divide esta base H2.
		jdbc.update("delete from coin_entries where kind in ('REVERSAL_OUT', 'REVERSAL_IN') and (ref_id like "
			+ "'p2p^_%' escape '^' or ref_id like 'contestacao:%')");
		jdbc.update("update coin_accounts set balance = coalesce((select sum(e.amount) from coin_entries e "
			+ "where e.account_id = coin_accounts.account_id), 0), version = version + 1");
	}

	@Test
	void envioDentroDaFranquiaSaiSemTaxaEReceptorRecebeCheio() throws Exception {
		var sender = carteira("fee_semtaxa_sender", 200);
		var receiver = carteira("fee_semtaxa_receiver", 0);
		long senderAntes = saldo(sender.userId());
		long receiverAntes = saldo(receiver.userId());

		var response = enviar(sender, "fee-semtaxa-receiver", 100_000, null, null);
		assertThat(response.get("taxa").asLong()).isZero();
		assertThat(response.get("isenta").asBoolean()).isTrue();
		assertThat(response.get("totalDebitado").asLong()).isEqualTo(100_000);
		assertThat(response.get("valorRecebido").asLong()).isEqualTo(100_000);
		assertThat(saldo(sender.userId())).isEqualTo(senderAntes - 100_000);
		assertThat(saldo(receiver.userId())).isEqualTo(receiverAntes + 100_000);
	}

	@Test
	void acumuladoNoMesEsgotaAFranquiaEDepoisCobra2PorCento() throws Exception {
		var sender = carteira("fee_acumula_sender", 1_000);
		var receiver = carteira("fee_acumula_receiver", 0);
		long senderAntes = saldo(sender.userId());
		long receiverAntes = saldo(receiver.userId());

		// 3 envios de 100 = 300 (a franquia inteira), todos isentos.
		for (int i = 0; i < 3; i++) {
			var r = enviar(sender, "fee-acumula-receiver", 100_000, "envio " + i, null);
			assertThat(r.get("taxa").asLong()).as("envio %d dentro da franquia", i + 1).isZero();
		}
		// O 4º envio é tributado inteiro: 2% de 100 faíscas = 2 faíscas.
		var quarto = enviar(sender, "fee-acumula-receiver", 100_000, "envio 4", null);
		assertThat(quarto.get("taxa").asLong()).isEqualTo(2_000);
		assertThat(quarto.get("totalDebitado").asLong()).isEqualTo(102_000);
		assertThat(quarto.get("valorRecebido").asLong()).isEqualTo(100_000);
		assertThat(saldo(sender.userId())).isEqualTo(senderAntes - 400_000 - 2_000);
		assertThat(saldo(receiver.userId())).isEqualTo(receiverAntes + 400_000);
		// A taxa foi registrada e para o cofre (as OUTRAS pessoas da suíte podem ter taxa no
		// mesmo período: o evento desta taxa é conferido pelo ref).
		assertThat(jdbc.queryForObject("select fee_mf from coin_fee_events where ref = ?", Long.class,
			quarto.get("refId").asText())).isEqualTo(2_000);
		assertThat(coins.supply().coerente()).isTrue();
	}

	@Test
	void franquiaParcialCobraSoODoExcedente() throws Exception {
		var sender = carteira("fee_parcial_sender", 1_000);
		carteira("fee_parcial_receiver", 0);
		enviar(sender, "fee-parcial-receiver", 200_000, "200", null); // usa 200 da franquia
		var r = enviar(sender, "fee-parcial-receiver", 150_000, "150", null); // 100 cobertas, 50 tributáveis
		assertThat(r.get("taxa").asLong()).isEqualTo(1_000); // 2% de 50 faíscas
		assertThat(r.get("totalDebitado").asLong()).isEqualTo(151_000);
	}

	@Test
	void gorjetaAteDezFaiscasEIsentaSemConsumirFranquia() throws Exception {
		var sender = carteira("fee_gorjeta_sender", 1_000);
		jdbc.update("delete from coin_fee_franchise where payer_id = ?", sender.userId());
		carteira("fee_gorjeta_receiver", 0);
		enviar(sender, "fee-gorjeta-receiver", 300_000, "esgota a franquia", null);
		var gorjeta = enviar(sender, "fee-gorjeta-receiver", 10_000, "valeu!", null, Boolean.TRUE);
		assertThat(gorjeta.get("taxa").asLong()).isZero();
		assertThat(gorjeta.get("motivo").asText()).isEqualTo("TIP");
		// A gorjeta não paga e NÃO avança a franquia.
		assertThat(jdbc.queryForObject("select used_mf from coin_fee_franchise where payer_id = ?", Long.class,
			sender.userId())).isEqualTo(300_000);
		// O MESMO envio sem a marca, com a franquia esgotada: pagaria 2% (2 faíscas) — a gorjeta é
		// o único motivo da isenção.
		var semMarca = enviar(sender, "fee-gorjeta-receiver", 100_000, "valeu de novo!", null);
		assertThat(semMarca.get("taxa").asLong()).isEqualTo(2_000);
	}

	@Test
	void valorSubFaiscaArredondaParaBaixoENadaEInventado() throws Exception {
		var sender = carteira("fee_arredonda_sender", 1_000);
		carteira("fee_arredonda_receiver", 0);
		enviar(sender, "fee-arredonda-receiver", 300_000, "esgota", null);
		// 1 milésimo tributado a 2% = 0,02 milésimo -> 0: abaixo do milésimo, nada é cobrado e nada
		// é inventado (nem faísca fracionária, nem taxa mínima).
		long antes = saldo(sender.userId());
		var r = enviar(sender, "fee-arredonda-receiver", 1, "1 milésimo", null);
		assertThat(r.get("taxa").asLong()).isZero();
		assertThat(r.get("totalDebitado").asLong()).as("só o valor saiu").isEqualTo(1);
		assertThat(jdbc.queryForObject("select fee_mf from coin_fee_events where ref = ?", Long.class,
			r.get("refId").asText())).as("evento da taxa registrado como 0").isZero();
		assertThat(saldo(sender.userId())).isEqualTo(antes - 1);
		assertThat(coins.supply().coerente()).isTrue();
	}

	@Test
	void cotacaoDaTaxaMostraTotalDebitadoAntesDeConfirmar() throws Exception {
		var sender = carteira("fee_cotacao_sender", 1_000);
		carteira("fee_cotacao_receiver", 0);
		enviar(sender, "fee-cotacao-receiver", 300_000, "esgota", null);
		var quote = read(mockMvc.perform(get("/carteira/transferencias/taxa").param("valor", "100000")
			.header("X-Session-Token", sender.token())).andExpect(status().isOk()).andReturn());
		assertThat(quote.get("valor").asLong()).isEqualTo(100_000);
		assertThat(quote.get("taxa").asLong()).isEqualTo(2_000);
		assertThat(quote.get("totalDebitado").asLong()).isEqualTo(102_000);
		assertThat(quote.get("franquiaRestante").asLong()).isZero();
	}

	@Test
	void doisEnviosSimultaneosNaoUsamOMesmoTrechoDeFranquia() throws Exception {
		var sender = carteira("fee_concorrente_sender", 1_000);
		carteira("fee_concorrente_a", 0);
		carteira("fee_concorrente_b", 0);
		// Franquia inteira consumida; duas transferências de 100 simultâneas precisam pagar AS DUAS.
		enviar(sender, "fee-concorrente-a", 300_000, "esgota", null);
		long cofreAntes = cofre();
		AtomicInteger comTaxa = new AtomicInteger();
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			CountDownLatch start = new CountDownLatch(1);
			Callable<Long> a = () -> {
				start.await();
				return enviar(sender, "fee-concorrente-a", 100_000, "simultâneo A", null).get("taxa").asLong();
			};
			Callable<Long> b = () -> {
				start.await();
				return enviar(sender, "fee-concorrente-b", 100_000, "simultâneo B", null).get("taxa").asLong();
			};
			List<Future<Long>> results = List.of(pool.submit(a), pool.submit(b));
			start.countDown();
			for (Future<Long> f : results) {
				if (f.get() > 0) {
					comTaxa.incrementAndGet();
				}
			}
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(comTaxa.get()).as("as duas pagaram a taxa").isEqualTo(2);
		assertThat(cofre()).isEqualTo(cofreAntes + 4_000);
		assertThat(coins.supply().coerente()).isTrue();
	}

	@Test
	void doisEnviosSimultaneosQueCruzamOFimDaFranquiaCobramSoODoExcedente() throws Exception {
		var sender = carteira("fee_cruza_sender", 1_000);
		jdbc.update("delete from coin_fee_franchise where payer_id = ?", sender.userId());
		carteira("fee_cruza_a", 0);
		carteira("fee_cruza_b", 0);
		// Franquia com 100 restantes; dois envios de 100 ao mesmo tempo: um usa os 100 restantes
		// (isento) e o outro paga a fração tributável + taxa; a soma tributável é 100, nunca 0.
		enviar(sender, "fee-cruza-a", 200_000, "usa 200", null);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		long somaTaxa;
		try {
			CountDownLatch start = new CountDownLatch(1);
			Callable<Long> a = () -> {
				start.await();
				return enviar(sender, "fee-cruza-a", 100_000, "cruzamento A", null).get("taxa").asLong();
			};
			Callable<Long> b = () -> {
				start.await();
				return enviar(sender, "fee-cruza-b", 100_000, "cruzamento B", null).get("taxa").asLong();
			};
			List<Future<Long>> results = List.of(pool.submit(a), pool.submit(b));
			start.countDown();
			somaTaxa = results.get(0).get() + results.get(1).get();
		}
		finally {
			pool.shutdownNow();
		}
		// Uma transferência de 100 total tributada paga 2 faíscas; a outra usa a franquia restante.
		assertThat(somaTaxa).isEqualTo(2_000);
		// O direito total do mês (o que a franquia cobriu em todas as transferências) é 300.
		assertThat(jdbc.queryForObject("select used_mf from coin_fee_franchise where payer_id = ?", Long.class,
			sender.userId())).isEqualTo(300_000);
	}

	@Test
	void retryDoMesmoPedidoNaoCobraNemConsomeDeNovo() throws Exception {
		var sender = carteira("fee_retry_sender", 1_000);
		jdbc.update("delete from coin_fee_franchise where payer_id = ?", sender.userId());
		carteira("fee_retry_receiver", 0);
		enviar(sender, "fee-retry-receiver", 300_000, "esgota", null);
		long antes = saldo(sender.userId());
		var primeira = enviar(sender, "fee-retry-receiver", 100_000, "retry", "fee-retry-key");
		var segunda = enviar(sender, "fee-retry-receiver", 100_000, "retry", "fee-retry-key");
		assertThat(segunda.get("refId").asText()).isEqualTo(primeira.get("refId").asText());
		assertThat(segunda.get("taxa").asLong()).isEqualTo(primeira.get("taxa").asLong());
		assertThat(saldo(sender.userId())).isEqualTo(antes - primeira.get("totalDebitado").asLong());
		assertThat(eventosNaRef(primeira.get("refId").asText())).isEqualTo(1);
	}

	@Test
	void duploCliqueEmSegundosCobraUmaVezSo() throws Exception {
		var sender = carteira("fee_duplo_sender", 1_000);
		carteira("fee_duplo_receiver", 0);
		enviar(sender, "fee-duplo-receiver", 300_000, "esgota", null);
		long antes = saldo(sender.userId());
		var r1 = enviar(sender, "fee-duplo-receiver", 100_000, "mesmo recado", "fee-duplo-1");
		// Os dois cliques levam chaves diferentes (é o que acontece no navegador): o retry
		// encontra o original pela chave e pelo dedupe de conteúdo; nada é cobrado de novo.
		var r2 = enviar(sender, "fee-duplo-receiver", 100_000, "mesmo recado", "fee-duplo-2");
		assertThat(r2.get("taxa").asLong()).isEqualTo(r1.get("taxa").asLong());
		assertThat(saldo(sender.userId())).isEqualTo(antes - r1.get("totalDebitado").asLong());
		assertThat(eventosNaRef(r1.get("refId").asText())).isEqualTo(1);
	}

	@Test
	void estornoDevolveValorETaxaSemApagarHistorico() throws Exception {
		var sender = carteira("fee_estorno_sender", 1_000);
		var receiver = carteira("fee_estorno_receiver", 0);
		enviar(sender, "fee-estorno-receiver", 300_000, "esgota", null);
		long senderAntes = saldo(sender.userId());
		long receiverAntes = saldo(receiver.userId());
		var r = enviar(sender, "fee-estorno-receiver", 400_000, "paguei errado", null);
		long taxa = r.get("taxa").asLong();
		assertThat(taxa).isEqualTo(8_000);
		String ref = r.get("refId").asText();
		long cofreAntes = cofre();
		long valor = 400_000;

		tx.execute(st -> {
			coins.reverseTransfer(receiver.userId(), sender.userId(), valor, ref, "teste de estorno");
			return null;
		});

		assertThat(saldo(sender.userId())).as("valor e taxa voltam").isEqualTo(senderAntes);
		assertThat(saldo(receiver.userId())).as("o valor sai do receptor").isEqualTo(receiverAntes);
		assertThat(cofre()).as("o cofre devolve a taxa").isEqualTo(cofreAntes - taxa);
		// Nada apagado: o histórico tem a transferência, a taxa e os dois pares espelho.
		assertThat(eventosNaRef(ref)).as("registro da taxa preservado").isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from coin_entries where ref_id in (?, ?) and kind in "
			+ "('REVERSAL_OUT', 'REVERSAL_IN')", Integer.class, ref, ref + ":taxa").intValue()).isEqualTo(4);
		assertThat(coins.supply().coerente()).isTrue();
	}

	@Test
	void faltaDeSaldoParaATaxaNaoMoveNada() throws Exception {
		var sender = carteira("fee_meio_sender", 1_000);
		carteira("fee_meio_receiver", 0);
		enviar(sender, "fee-meio-receiver", 300_000, "esgota", null);
		long saldoAgora = saldo(sender.userId());
		long cofreAntes = cofre();
		// valor + 2% do excedente passa do saldo por pouco: recusado ANTES de qualquer lançamento.
		long valor = saldoAgora; // a taxa de (saldo - 300) × 2% > 0
		MvcResult recusa = mockMvc.perform(post("/carteira/transferencias").header("X-Session-Token", sender.token())
			.header("Idempotency-Key", "fee-meio-1").contentType(MediaType.APPLICATION_JSON)
			.content(objectMapper.writeValueAsString(Map.of("toUsername", "fee-meio-receiver", "amount",
				valor, "message", "sem saldo para a taxa"))))
			.andReturn();
		// Teto de conta nova (500/dia) ou saldo atravessado ANTES do ledger: nada do pedido se move.
		assertThat(recusa.getResponse().getStatus()).isIn(400, 403);
		assertThat(objectMapper.readTree(recusa.getResponse().getContentAsString()).get("code").asText())
			.isIn("INSUFFICIENT_SPARKS", "NEW_ACCOUNT_LIMIT");
		assertThat(saldo(sender.userId())).as("sem lançamento parcial").isEqualTo(saldoAgora);
		assertThat(cofre()).as("nenhuma taxa cobrada").isEqualTo(cofreAntes);
		assertThat(jdbc.queryForObject("select count(*) from coin_fee_events where payer_id = ?", Integer.class,
			sender.userId())).as("a recusa não consumiu franquia").isEqualTo(1);
		assertThat(coins.supply().coerente()).isTrue();
	}

	@Test
	void estornoPelaContestacaoDevolveATaxa() throws Exception {
		var admin = new TestAuthHelper(mockMvc, objectMapper).authenticate("group-admin");
		var victima = carteira("fee_contesta_victima", 1_000);
		carteira("fee_contesta_golpista", 0);
		long antes = saldo(victima.userId());
		var r = enviar(victima, "fee-contesta-golpista", 400_000, "paguei por um jogo", null);
		String ref = r.get("refId").asText();
		MvcResult contestado = mockMvc.perform(post("/carteira/transacoes/" + ref + "/contestar")
				.header("X-Session-Token", victima.token()).header("Idempotency-Key", "fee-contesta-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("reason", "golpe",
					"description", "Paguei e nunca recebi o jogo combinado."))))
			.andReturn();
		assertThat(contestado.getResponse().getStatus()).as(contestado.getResponse().getContentAsString())
			.isEqualTo(200);
		String disputeId = objectMapper.readTree(contestado.getResponse().getContentAsString()).get("id").asText();
		mockMvc.perform(post("/admin/carteira/disputas/" + disputeId + "/deferir")
				.header("X-Session-Token", admin.token()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("note", "golpe confirmado"))))
			.andExpect(status().isOk());
		assertThat(saldo(victima.userId())).as("valor e taxa de volta").isEqualTo(antes);
		assertThat(coins.supply().coerente()).isTrue();

		// A taxa pode ficar com created_at até 1 µs ANTES da transferência (o MySQL trunca o
		// Instant no DATETIME). Ler "o primeiro lançamento do ref" devolvia o FEE_OUT e a
		// contestação respondia TRANSFER_NOT_FOUND: a leitura tem de ser pelo tipo.
		var outra = carteira("fee_contesta_outra", 1_000);
		var outro = enviar(outra, "fee-contesta-golpista", 400_000, "outro envio", null);
		String outroRef = outro.get("refId").asText();
		jdbc.update("update coin_entries set created_at = dateadd('MICROSECOND', -1, created_at) "
			+ "where account_id = ? and ref_id = ? and kind = 'FEE_OUT'", outra.userId(), outroRef);
		assertThat(jdbc.queryForObject("select count(*) from coin_entries where account_id = ? and ref_id = ? "
			+ "and kind = 'FEE_OUT'", Integer.class, outra.userId(), outroRef)).as("o outro envio tem taxa")
			.isEqualTo(1);
		mockMvc.perform(post("/carteira/transacoes/" + outroRef + "/contestar")
				.header("X-Session-Token", outra.token()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("reason", "golpe",
					"description", "Paguei e nunca recebi o jogo combinado."))))
			.andExpect(status().isOk());
	}

	// ------------------------------------------------------------------------------------------

	/** Conta de teste com genesis + presença + o saldo extra PEDIDO (lançado no ledger). */
	private TestAuthHelper.AuthSession carteira(String username, long faiscas) throws Exception {
		criarUsuario(username);
		var session = new TestAuthHelper(mockMvc, objectMapper).authenticate(username);
		mockMvc.perform(get("/carteira").header("X-Session-Token", session.token())).andExpect(status().isOk());
		// A conta é recém-criada: o teto de conta nova (500/dia) olha o created_at do SNAPSHOT da
		// conta. A fixture o coloca com 30 dias (o cenário é da taxa, não do teto).
		jdbc.update("update coin_accounts set created_at = ? where account_id = ?",
			java.sql.Timestamp.from(java.time.Instant.now().minus(java.time.Duration.ofDays(30))), session.userId());
		// Os lançamentos de fixture da conta (presença e saldo de teste) recuam para fora da janela
		// do dia: o teto de conta nova soma todo débito do dia, e os envios desta classe seriam
		// barrados pelo teto, não pela regra da taxa.
		jdbc.update("update coin_entries set created_at = ? where account_id = ? and ref_id not like 'p2p^_%' "
			+ "escape '^'", java.sql.Timestamp.from(java.time.Instant.now().minus(java.time.Duration.ofDays(30))),
			session.userId());
		if (faiscas > 0) {
			tx.execute(st -> {
				long saldoAtual = coins.balance(session.userId());
				if (saldoAtual < faiscas * 1_000L) {
					coins.grantPrize(session.userId(), faiscas * 1_000L - saldoAtual, "teste-saldo:" + username,
						"Saldo de teste");
				}
				return null;
			});
		}
		return session;
	}

	private tools.jackson.databind.JsonNode enviar(TestAuthHelper.AuthSession from, String to, long amount,
			String message, String key) throws Exception {
		return enviar(from, to, amount, message, key, null);
	}

	private tools.jackson.databind.JsonNode enviar(TestAuthHelper.AuthSession from, String to, long amount,
			String message, String key, Boolean tip) throws Exception {
		var body = new java.util.LinkedHashMap<String, Object>();
		body.put("toUsername", to);
		body.put("amount", amount);
		if (message != null) {
			body.put("message", message);
		}
		if (tip != null) {
			body.put("tip", tip);
		}
		var builder = post("/carteira/transferencias").header("X-Session-Token", from.token())
			.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
		// A API exige a chave; sem uma explícita (retry, duplo clique testados em outro caso), é única.
		builder.header("Idempotency-Key", key != null ? key : "fee-" + UUID.randomUUID());
		MvcResult result = mockMvc.perform(builder).andReturn();
		assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
		return objectMapper.readTree(result.getResponse().getContentAsString());
	}

	/** A conta de destino precisa existir antes do envio (o username vira "nome-taxa"). */
	private void criarUsuario(String username) throws Exception {
		new TestAuthHelper(mockMvc, objectMapper).authenticate(username);
	}

	private String usuarioPorNome(String username) {
		return jdbc.queryForObject("select id from users where username = ?", String.class, username);
	}

	private long saldo(String userId) {
		return coins.balance(userId);
	}

	private long cofre() {
		return jdbc.queryForObject("select balance from coin_accounts where account_id = ?", Long.class, TREASURY);
	}


	/** O que a franquia do mês já cobriu para esta pessoa (soma do trecho coberto nos eventos). */
	private long franchiseCovered(String userId) {
		Long used = jdbc.queryForObject("select coalesce(sum(franchise_used_mf), 0) from coin_fee_events "
			+ "where payer_id = ?", Long.class, userId);
		return used == null ? 0 : used;
	}

	private int eventosNaRef(String ref) {
		return jdbc.queryForObject("select count(*) from coin_fee_events where ref = ?", Integer.class, ref);
	}

	private tools.jackson.databind.JsonNode read(MvcResult result) throws Exception {
		return objectMapper.readTree(result.getResponse().getContentAsString());
	}
}
