package com.socialcoisa.rede.games.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.socialcoisa.rede.games.application.port.out.GameRepository;
import com.socialcoisa.rede.games.domain.Game;
import com.socialcoisa.rede.identity.application.EmailService;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = "spring.task.scheduling.enabled=false")
@AutoConfigureMockMvc
class GameSpendingShareTests {

	@Autowired private MockMvc mockMvc;
	@Autowired private ObjectMapper objectMapper;
	@Autowired private GameRepository games;
	@Autowired private com.socialcoisa.rede.games.application.GameService gamesBean;
	@Autowired private com.socialcoisa.rede.coin.application.port.out.CoinLedgerRepository ledger;
	@Autowired private org.springframework.transaction.PlatformTransactionManager transacao;
	@MockitoBean private EmailService emailService;

	@Test
	void dozeGastosNaoConsomemCompartilhamentosNemInflamAMetrica() throws Exception {
		when(emailService.sendHtml(anyString(), anyString(), anyString())).thenReturn(true);
		var jogador = new TestAuthHelper(mockMvc, objectMapper).authenticate("b3_gasto_jogador");
		String sufixo = UUID.randomUUID().toString().replace("-", "");
		String jogoId = "game_b3_" + sufixo;
		Instant criadoEm = Instant.now().minusSeconds(60);
		games.save(Game.submit(jogoId, jogador.userId(), "gasto-b3-" + sufixo, "Jogo de gastos",
			null, null, "https://8.8.8.8/b3", null, criadoEm)
			.approve("revisor_b3", "Aprovado", criadoEm));

		long inicial = saldo(jogador);
		assertThat(inicial).isGreaterThanOrEqualTo(120L);

		for (int i = 0; i < 12; i++) {
			mockMvc.perform(post("/games/" + jogoId + "/despesas")
					.header("X-Session-Token", jogador.token())
					.header("Idempotency-Key", "b3-despesa-" + sufixo + "-" + i)
					.contentType(MediaType.APPLICATION_JSON)
					.content(objectMapper.writeValueAsString(Map.of(
						"amount", 20L, "motivo", "Item do jogo", "requestId", "b3-" + sufixo + "-" + i))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("DEBITED"));
		}
		assertThat(saldo(jogador)).isEqualTo(inicial - 240L);

		mockMvc.perform(post("/games/" + jogoId + "/compartilhar")
				.header("X-Session-Token", jogador.token())
				.header("Idempotency-Key", "b3-compartilhar-" + sufixo)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("texto", "Concluí a primeira fase."))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("SHARED"));

		var metricas = mockMvc.perform(get("/games/" + jogoId + "/analytics")
				.header("X-Session-Token", jogador.token())
				.param("days", "2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.series.length()").value(2))
			.andReturn();
		long compartilhamentos = objectMapper.readTree(metricas.getResponse().getContentAsString())
			.get("series").valueStream()
			.mapToLong(dia -> dia.get("shares").asLong())
			.sum();
		assertThat(compartilhamentos).isEqualTo(1L);
	}

	/**
	 * #1413: o criador confere a despesa pelo id do pedido, e quem não criou o jogo não vê nada.
	 */
	@Test
	void criadorConfereADespesaPeloPedidoENinguemMaisVe() throws Exception {
		when(emailService.sendHtml(anyString(), anyString(), anyString())).thenReturn(true);
		var criador = new TestAuthHelper(mockMvc, objectMapper).authenticate("b4_criador_despesa");
		var jogador = new TestAuthHelper(mockMvc, objectMapper).authenticate("b4_jogador_despesa");
		String sufixo = UUID.randomUUID().toString().replace("-", "");
		String jogoId = "game_b4_" + sufixo;
		Instant criadoEm = Instant.now().minusSeconds(60);
		games.save(Game.submit(jogoId, criador.userId(), "despesa-b4-" + sufixo, "Jogo de status",
			null, null, "https://8.8.8.8/b4", null, criadoEm)
			.approve("revisor_b4", "Aprovado", criadoEm));
		String pedido = "b4-" + sufixo;
		assertThat(saldo(jogador)).isGreaterThanOrEqualTo(50L);

		mockMvc.perform(post("/games/" + jogoId + "/despesas")
				.header("X-Session-Token", jogador.token())
				.header("Idempotency-Key", "b4-despesa-" + sufixo)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("amount", 50L, "motivo", "Skin azul",
					"requestId", pedido))))
			.andExpect(status().isOk());

		mockMvc.perform(get("/games/" + jogoId + "/despesas/" + pedido)
				.header("X-Session-Token", criador.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("DEBITED"))
			.andExpect(jsonPath("$.requestId").value(pedido))
			.andExpect(jsonPath("$.amount").value(50))
			.andExpect(jsonPath("$.motivo").value("Skin azul"));

		mockMvc.perform(get("/games/" + jogoId + "/despesas/" + pedido)
				.header("X-Session-Token", jogador.token()))
			.andExpect(status().isForbidden());

		mockMvc.perform(get("/games/" + jogoId + "/despesas/nunca-" + sufixo)
				.header("X-Session-Token", criador.token()))
			.andExpect(status().isNotFound());
	}

	/** Sem faísca para pagar, a despesa é recusada com o código que o jogo distingue (#1413). */
	@Test
	void semSaldoADespesaVoltaComoFaiscasInsuficientes() throws Exception {
		when(emailService.sendHtml(anyString(), anyString(), anyString())).thenReturn(true);
		var criador = new TestAuthHelper(mockMvc, objectMapper).authenticate("b4_criador_caro");
		var jogador = new TestAuthHelper(mockMvc, objectMapper).authenticate("b4_jogador_caro");
		String sufixo = UUID.randomUUID().toString().replace("-", "");
		String jogoId = "game_b4c_" + sufixo;
		Instant criadoEm = Instant.now().minusSeconds(60);
		games.save(Game.submit(jogoId, criador.userId(), "despesa-caro-" + sufixo, "Jogo caro",
			null, null, "https://8.8.8.8/b4c", null, criadoEm)
			.approve("revisor_b4c", "Aprovado", criadoEm));
		long saldo = saldo(jogador);

		mockMvc.perform(post("/games/" + jogoId + "/despesas")
				.header("X-Session-Token", jogador.token())
				.header("Idempotency-Key", "b4-caro-" + sufixo)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("amount", saldo + 1_000L, "motivo", "Item caro",
					"requestId", "b4-caro-" + sufixo))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INSUFFICIENT_SPARKS"));

		assertThat(saldo(jogador)).isEqualTo(saldo);
	}

	@Test
	void doisGastosSimultaneosComSaldoParaUmSoDebitamUmaVez() throws Exception {
		when(emailService.sendHtml(anyString(), anyString(), anyString())).thenReturn(true);
		var jogador = new TestAuthHelper(mockMvc, objectMapper).authenticate("b3_gasto_corrida");
		String sufixo = UUID.randomUUID().toString().replace("-", "");
		String jogoId = "game_b3_corrida_" + sufixo;
		Instant criadoEm = Instant.now().minusSeconds(60);
		games.save(Game.submit(jogoId, jogador.userId(), "gasto-corrida-" + sufixo, "Jogo da corrida",
			null, null, "https://8.8.8.8/corrida", null, criadoEm)
			.approve("revisor_b3", "Aprovado", criadoEm));
		long inicial = saldo(jogador);
		long valor = com.socialcoisa.rede.coin.application.CoinService.MIN_GAME_SPEND;
		assertThat(inicial).isGreaterThanOrEqualTo(valor);

		// As duas threads abrem a própria transação e chamam o gasto sem passar por MockMvc (o bean
		// do contexto do teste não tem o @Transactional entre threads). As transações ficam ABERTAS
		// até as duas terem chamado: é a janela em que a conferência por fora deixava as duas
		// passarem. Um pedido debita; o outro é recusado POR SALDO — o 409 de concorrência seria o
		// débito recusando versão, que é o defeito, não a regra.
		var chamaram = new java.util.concurrent.CountDownLatch(2);
		var trancar = new java.util.concurrent.CountDownLatch(1);
		var tarefas = new java.util.ArrayList<java.util.concurrent.Callable<Throwable>>();
		for (String pedido : new String[] {"a", "b"}) {
			tarefas.add(() -> new org.springframework.transaction.support.TransactionTemplate(transacao)
				.execute(status -> {
					// Sem a marca: a transação commita de verdade, e o dinheiro da vencedora fica
					// visível para a leitura de fora (rollback some com o crédito e nenhuma compra sobra).
					try {
						gamesBean.spendInGame(jogador.userId(), jogoId, valor, "Corrida",
							"corrida-b3-" + sufixo + "-" + pedido);
						return null;
					}
					catch (RuntimeException e) {
						return e;
					}
					finally {
						chamaram.countDown();
						try {
							trancar.await(10, java.util.concurrent.TimeUnit.SECONDS);
						}
						catch (InterruptedException e) {
							Thread.currentThread().interrupt();
						}
					}
				}));
		}
		var falhas = new java.util.ArrayList<Throwable>();
		try (var piscina = java.util.concurrent.Executors.newFixedThreadPool(2)) {
			var primeiros = java.util.stream.Stream.of(piscina.submit(() -> tarefas.get(0).call()),
					piscina.submit(() -> tarefas.get(1).call()))
				.toList();
			// Espera as duas chegarem no gasto; o banco serializa o lock. O prazo folgado cobre o
			// tempo do H2 de bloquear a segunda e esperar a primeira soltar.
			if (!chamaram.await(30, java.util.concurrent.TimeUnit.SECONDS)) {
				throw new AssertionError("os dois pedidos não chegaram ao gasto a tempo");
			}
			trancar.countDown();
			primeiros.forEach(f -> {
				try {
					var erro = f.get(30, java.util.concurrent.TimeUnit.SECONDS);
					if (erro != null) falhas.add(erro);
				}
				catch (Exception e) {
					falhas.add(e);
				}
			});
		}
		// A recusa por saldo sobe direto de quem perdeu a conta na conferência; quem esperou o lock
		// dentro da transação encontra a transação marcada para rollback por dentro (o ApiException
		// da conferência) e o Spring traduz isso no commit. As duas formas são a mesma recusa por
		// saldo, nunca o 409 de concorrência — esse sim seria o defeito.
		assertThat(falhas).isNotEmpty().allMatch(f -> {
			if (f instanceof java.util.concurrent.ExecutionException ee) {
				Throwable causa = ee.getCause();
				if (causa instanceof org.springframework.transaction.UnexpectedRollbackException) return true;
				f = causa != null ? causa : f;
			}
			Throwable t = f;
			while (t != null && !(t instanceof com.socialcoisa.rede.shared.web.ApiException)) t = t.getCause();
			return t != null && "Faíscas insuficientes.".equals(t.getMessage());
		}, "a recusa e por saldo, nunca 409");
		assertThat(comprasDoJogador(jogador)).isEqualTo(1L);
		assertThat(saldo(jogador)).isEqualTo(inicial - valor);
	}

	@Test
	void pedidoAcimaDoSaldoERecusadoPelaConferenciaSemLancamento() throws Exception {
		when(emailService.sendHtml(anyString(), anyString(), anyString())).thenReturn(true);
		var jogador = new TestAuthHelper(mockMvc, objectMapper).authenticate("b3_gasto_caro");
		String sufixo = UUID.randomUUID().toString().replace("-", "");
		String jogoId = "game_b3_caro_" + sufixo;
		Instant criadoEm = Instant.now().minusSeconds(60);
		games.save(Game.submit(jogoId, jogador.userId(), "gasto-caro-" + sufixo, "Jogo caro",
			null, null, "https://8.8.8.8/caro", null, criadoEm)
			.approve("revisor_b3", "Aprovado", criadoEm));
		long inicial = saldo(jogador);
		long pedido = inicial + 1;

		// Pedido acima do saldo: a conferência recusa pelo valor, e não sobra lançamento — nem o
		// débito do jogador, nem a entrada da tesouraria.
		mockMvc.perform(post("/games/" + jogoId + "/despesas")
				.header("X-Session-Token", jogador.token())
				.header("Idempotency-Key", "b3-caro-valor-" + sufixo)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("amount", pedido, "motivo", "Item",
					"requestId", "b3-caro-valor-" + sufixo))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INSUFFICIENT_SPARKS"));
		assertThat(saldo(jogador)).isEqualTo(inicial);
		assertThat(comprasDoJogador(jogador)).isZero();
	}

	@Test
	void pisoDeGastoRecusaAbaixoEDebitaOValorRealAcima() throws Exception {
		when(emailService.sendHtml(anyString(), anyString(), anyString())).thenReturn(true);
		var jogador = new TestAuthHelper(mockMvc, objectMapper).authenticate("b3_gasto_piso");
		String sufixo = UUID.randomUUID().toString().replace("-", "");
		String jogoId = "game_b3_piso_" + sufixo;
		Instant criadoEm = Instant.now().minusSeconds(60);
		games.save(Game.submit(jogoId, jogador.userId(), "gasto-piso-" + sufixo, "Jogo do piso",
			null, null, "https://8.8.8.8/piso", null, criadoEm)
			.approve("revisor_b3", "Aprovado", criadoEm));
		long inicial = saldo(jogador);

		// Borda de baixo: abaixo do piso é recusado como valor inválido, e nada sai da carteira.
		mockMvc.perform(post("/games/" + jogoId + "/despesas")
				.header("X-Session-Token", jogador.token())
				.header("Idempotency-Key", "b3-piso-" + sufixo)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("amount", 19L, "motivo", "Item", "requestId",
					"b3-piso-" + sufixo))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_AMOUNT"));
		assertThat(saldo(jogador)).isEqualTo(inicial);

		// Borda de cima: acima do saldo a conferência com a conta travada já recusa, sem deixar
		// lançamento (nem o débito do jogador, nem a entrada da tesouraria).
		mockMvc.perform(post("/games/" + jogoId + "/despesas")
				.header("X-Session-Token", jogador.token())
				.header("Idempotency-Key", "b3-caro-" + sufixo)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("amount", inicial + 1, "motivo", "Item",
					"requestId", "b3-caro-" + sufixo))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INSUFFICIENT_SPARKS"));
		assertThat(saldo(jogador)).isEqualTo(inicial);
		assertThat(comprasDoJogador(jogador)).isZero();
	}

	private long comprasDoJogador(TestAuthHelper.AuthSession jogador) {
		return ledger.refIdsOf(jogador.userId(),
			com.socialcoisa.rede.coin.domain.CoinEntry.Kind.PURCHASE).size();
	}

	private long saldo(TestAuthHelper.AuthSession jogador) throws Exception {
		var result = mockMvc.perform(get("/carteira").header("X-Session-Token", jogador.token()))
			.andExpect(status().isOk())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("balance").asLong();
	}
}
