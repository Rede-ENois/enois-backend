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
		assertThat(inicial).isGreaterThanOrEqualTo(12L);

		for (int i = 0; i < 12; i++) {
			mockMvc.perform(post("/games/" + jogoId + "/despesas")
					.header("X-Session-Token", jogador.token())
					.header("Idempotency-Key", "b3-despesa-" + sufixo + "-" + i)
					.contentType(MediaType.APPLICATION_JSON)
					.content(objectMapper.writeValueAsString(Map.of(
						"amount", 1L, "motivo", "Item do jogo", "requestId", "b3-" + sufixo + "-" + i))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("DEBITED"));
		}
		assertThat(saldo(jogador)).isEqualTo(inicial - 12L);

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
		assertThat(saldo(jogador)).isGreaterThanOrEqualTo(2L);

		mockMvc.perform(post("/games/" + jogoId + "/despesas")
				.header("X-Session-Token", jogador.token())
				.header("Idempotency-Key", "b4-despesa-" + sufixo)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("amount", 2L, "motivo", "Skin azul",
					"requestId", pedido))))
			.andExpect(status().isOk());

		mockMvc.perform(get("/games/" + jogoId + "/despesas/" + pedido)
				.header("X-Session-Token", criador.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("DEBITED"))
			.andExpect(jsonPath("$.requestId").value(pedido))
			.andExpect(jsonPath("$.amount").value(2))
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
	void doisGastosDoMesmoPedidoNaMesmaContaDebitamUmaVez() throws Exception {
		when(emailService.sendHtml(anyString(), anyString(), anyString())).thenReturn(true);
		var jogador = new TestAuthHelper(mockMvc, objectMapper).authenticate("b3_gasto_corrida");
		String sufixo = UUID.randomUUID().toString().replace("-", "");
		String jogoId = "game_b3_corrida_" + sufixo;
		Instant criadoEm = Instant.now().minusSeconds(60);
		games.save(Game.submit(jogoId, jogador.userId(), "gasto-corrida-" + sufixo, "Jogo da corrida",
			null, null, "https://8.8.8.8/corrida", null, criadoEm)
			.approve("revisor_b3", "Aprovado", criadoEm));
		long inicial = saldo(jogador);
		assertThat(inicial).isGreaterThanOrEqualTo(3L);

		// Os dois pedidos levam o mesmo requestId: é o caso em que o jogo repete o pedido depois de
		// não ver a resposta. A segunda chamada não pode debitar outra vez — nem cair na
		// conferência de saldo que já saiu, nem no débito depois dela.
		for (int i = 0; i < 2; i++) {
			mockMvc.perform(post("/games/" + jogoId + "/despesas")
					.header("X-Session-Token", jogador.token())
					.header("Idempotency-Key", "b3-corrida-" + sufixo + "-" + i)
					.contentType(MediaType.APPLICATION_JSON)
					.content(objectMapper.writeValueAsString(Map.of(
						"amount", 1L, "motivo", "Corrida", "requestId", "b3-corrida-pedido-" + sufixo))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("DEBITED"));
		}
		assertThat(saldo(jogador)).isEqualTo(inicial - 1L);
	}

	private long saldo(TestAuthHelper.AuthSession jogador) throws Exception {
		var result = mockMvc.perform(get("/carteira").header("X-Session-Token", jogador.token()))
			.andExpect(status().isOk())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("balance").asLong();
	}
}
