package com.socialcoisa.rede.games.adapters.in.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.ObjectMapper;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

/**
 * Progresso dos jogos vinculado à conta (épico "Proposta: vincular o progresso dos jogos à
 * conta"): trocar de aparelho ou limpar dados não perde o histórico. O estado é opaco para o
 * servidor; último estado vence; o progresso é privado do dono.
 *
 * O vínculo (#514) é o consentimento: o jogo pede (`enois:link`), a pessoa aceita
 * (`PUT /games/{id}/vinculo`) e só então o jogo grava progresso e recebe identidade. Desvincular
 * apaga o progresso e para de emitir tokens. A lista de vinculados mostra o que a conta aceitou,
 * sem os jogos que não estão mais publicados.
 */
@SpringBootTest
@AutoConfigureMockMvc
class GameProgressTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	private TestAuthHelper helper;

	@org.springframework.test.context.DynamicPropertySource
	static void adminAllowlist(org.springframework.test.context.DynamicPropertyRegistry registry) {
		registry.add("rede.admin.emails", () -> "gprog_admin@test.com");
	}

	@BeforeEach
	void setUp() {
		helper = new TestAuthHelper(mockMvc, objectMapper);
	}

	private TestAuthHelper.AuthSession auth(String name) throws Exception {
		return helper.authenticate(name);
	}

	private String publicar(String titulo, String url) throws Exception {
		var criador = auth("gprog_admin");
		MvcResult submitted = mockMvc.perform(post("/games")
				.header("X-Session-Token", criador.token())
				.header("Idempotency-Key", "gprog-submit-" + titulo.hashCode())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("title", titulo, "url", url))))
			.andExpect(status().isOk())
			.andReturn();
		String gameId = objectMapper.readTree(submitted.getResponse().getContentAsString()).get("id").asText();
		mockMvc.perform(post("/admin/games/" + gameId + "/approve")
				.header("X-Session-Token", criador.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("note", "ok"))))
			.andExpect(status().isOk());
		return gameId;
	}

	private void vincular(String gameId, String token) throws Exception {
		mockMvc.perform(put("/games/" + gameId + "/vinculo").header("X-Session-Token", token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.vinculado").value(true));
	}

	/** Sem estado nenhum, a leitura devolve nulo — o jogo começa do zero do lado dele. */
	@Test
	void leituraSemProgressoDevolveNulo() throws Exception {
		var jogador = auth("gprog_leitura");
		String gameId = publicar("Leitura sem progresso", "https://8.8.8.8/gprog-leitura");

		mockMvc.perform(get("/games/" + gameId + "/progresso").header("X-Session-Token", jogador.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.gameId").value(gameId))
			.andExpect(jsonPath("$.progresso").value(org.hamcrest.Matchers.nullValue()));
	}

	/** O coração do épico: gravou em um dispositivo, abriu em outro, o progresso está lá. */
	@Test
	void progressoSalvoSobreviveATrocaDeDispositivo() throws Exception {
		var jogador = auth("gprog_multi");
		String gameId = publicar("Multi aparelho", "https://8.8.8.8/gprog-multi");
		vincular(gameId, jogador.token());
		String estado = "{\"nivel\":3,\"pontos\":120,\"fase\":\"floresta\"}";

		mockMvc.perform(put("/games/" + gameId + "/progresso").header("X-Session-Token", jogador.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("state", estado))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.progresso").value(estado));

		// "Outro dispositivo": uma sessão nova da mesma conta lê o mesmo estado.
		var mesmaConta = auth("gprog_multi");
		mockMvc.perform(get("/games/" + gameId + "/progresso").header("X-Session-Token", mesmaConta.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.progresso").value(estado));
	}

	/** Último estado vence: o PUT substitui o inteiro, sem remendar história antiga. */
	@Test
	void segundoPutSubstituiOEstado() throws Exception {
		var jogador = auth("gprog_substitui");
		String gameId = publicar("Substitui", "https://8.8.8.8/gprog-substitui");
		vincular(gameId, jogador.token());

		mockMvc.perform(put("/games/" + gameId + "/progresso").header("X-Session-Token", jogador.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("state", "{\"nivel\":1}"))))
			.andExpect(status().isOk());

		MvcResult salvo = mockMvc.perform(put("/games/" + gameId + "/progresso").header("X-Session-Token", jogador.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("state", "{\"nivel\":2,\"chefao\":true}"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.updatedAt").isNotEmpty()).andReturn();

		// O PUT e o GET serializam o mesmo instante com precisões diferentes (nanos vs micros do
		// banco): compara o INSTANTE, não a string.
		String updatedAt = objectMapper.readTree(salvo.getResponse().getContentAsString(
			java.nio.charset.StandardCharsets.UTF_8)).get("updatedAt").asString();

		MvcResult leitura = mockMvc.perform(get("/games/" + gameId + "/progresso").header("X-Session-Token", jogador.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.progresso").value("{\"nivel\":2,\"chefao\":true}"))
			.andReturn();

		String updatedAtGet = objectMapper.readTree(leitura.getResponse().getContentAsString(
			java.nio.charset.StandardCharsets.UTF_8)).get("updatedAt").asString();
		// O banco arredonda nanos para micros (às vezes 1 micro abaixo do instante da JVM): o
		// carimbo do GET tem que ser o MESMO instante dentro de 1 micro — o que o cliente usa é
		// comparar "é mais novo que o meu?", não a igualdade exata de strings.
		org.assertj.core.api.Assertions
			.assertThat(java.time.Duration.between(java.time.Instant.parse(updatedAt),
				java.time.Instant.parse(updatedAtGet)).abs())
			.isLessThanOrEqualTo(java.time.Duration.of(1, java.time.temporal.ChronoUnit.MICROS));
	}

	/** O progresso é privado do dono: outra conta lê nulo e não sobrescreve o alheio. */
	@Test
	void progressoEPrivadoDoDono() throws Exception {
		var dona = auth("gprog_privado_dona");
		var outra = auth("gprog_privado_outra");
		String gameId = publicar("Privado", "https://8.8.8.8/gprog-privado");
		vincular(gameId, dona.token());
		vincular(gameId, outra.token());

		mockMvc.perform(put("/games/" + gameId + "/progresso").header("X-Session-Token", dona.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("state", "{\"sala\":7}"))))
			.andExpect(status().isOk());

		mockMvc.perform(get("/games/" + gameId + "/progresso").header("X-Session-Token", outra.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.progresso").value("{}"));

		// A outra grava o dela; o da dona fica intacto.
		mockMvc.perform(put("/games/" + gameId + "/progresso").header("X-Session-Token", outra.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("state", "{\"sala\":1}"))))
			.andExpect(status().isOk());
		mockMvc.perform(get("/games/" + gameId + "/progresso").header("X-Session-Token", dona.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.progresso").value("{\"sala\":7}"));
	}

	/** Estado vazio não é progresso; estado gigante não é backup de dados arbitrários. */
	@Test
	void recusaEstadoVazioOuGrande() throws Exception {
		var jogador = auth("gprog_recusa");
		String gameId = publicar("Recusa", "https://8.8.8.8/gprog-recusa");
		vincular(gameId, jogador.token());

		mockMvc.perform(put("/games/" + gameId + "/progresso").header("X-Session-Token", jogador.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("state", "   "))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("PROGRESSO_VAZIO"));

		String gigante = "x".repeat(32_001);
		mockMvc.perform(put("/games/" + gameId + "/progresso").header("X-Session-Token", jogador.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("state", gigante))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("PROGRESSO_GRANDE"));
	}

	/** Gravar sem o vínculo não cria o vínculo: o PUT sozinho responde LINK_REQUIRED. */
	@Test
	void putSemVinculoRecusa() throws Exception {
		var jogador = auth("gprog_sem_vinculo");
		String gameId = publicar("Sem vinculo", "https://8.8.8.8/gprog-sem-vinculo");

		mockMvc.perform(put("/games/" + gameId + "/progresso").header("X-Session-Token", jogador.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("state", "{\"x\":1}"))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("LINK_REQUIRED"));
	}

	/** A identidade do jogo só sai depois do vínculo; desvincular para de emitir. */
	@Test
	void identidadeExigeVinculo() throws Exception {
		var jogador = auth("gprog_identidade");
		String gameId = publicar("Identidade", "https://8.8.8.8/gprog-identidade");

		mockMvc.perform(post("/games/" + gameId + "/identity").header("X-Session-Token", jogador.token()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("LINK_REQUIRED"));

		vincular(gameId, jogador.token());
		mockMvc.perform(post("/games/" + gameId + "/identity").header("X-Session-Token", jogador.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.token").isNotEmpty());

		mockMvc.perform(delete("/games/" + gameId + "/vinculo").header("X-Session-Token", jogador.token()))
			.andExpect(status().isOk());
		mockMvc.perform(post("/games/" + gameId + "/identity").header("X-Session-Token", jogador.token()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("LINK_REQUIRED"));
		mockMvc.perform(get("/games/" + gameId + "/progresso").header("X-Session-Token", jogador.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.progresso").value(org.hamcrest.Matchers.nullValue()));
	}

	/** Vincular entra na lista; desvincular apaga o progresso guardado e sai da lista. */
	@Test
	void listaVinculadosEDesvincular() throws Exception {
		var jogador = auth("gprog_lista");
		String primeiro = publicar("Lista um", "https://8.8.8.8/gprog-lista-1");
		String segundo = publicar("Lista dois", "https://8.8.8.8/gprog-lista-2");

		vincular(primeiro, jogador.token());
		vincular(segundo, jogador.token());

		mockMvc.perform(get("/games/vinculados").header("X-Session-Token", jogador.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == '" + primeiro + "')].title").value("Lista um"))
			.andExpect(jsonPath("$[?(@.id == '" + segundo + "')].title").value("Lista dois"));

		mockMvc.perform(put("/games/" + primeiro + "/progresso").header("X-Session-Token", jogador.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("state", "{\"fase\":2}"))))
			.andExpect(status().isOk());
		mockMvc.perform(delete("/games/" + primeiro + "/vinculo").header("X-Session-Token", jogador.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.vinculado").value(false));

		mockMvc.perform(get("/games/vinculados").header("X-Session-Token", jogador.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == '" + primeiro + "')]").isEmpty())
			.andExpect(jsonPath("$[?(@.id == '" + segundo + "')]").isNotEmpty());
		mockMvc.perform(get("/games/" + primeiro + "/progresso").header("X-Session-Token", jogador.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.progresso").value(org.hamcrest.Matchers.nullValue()));
	}

	/** Jogo que não está publicado não recebe vínculo, e vínculo antigo não aparece na lista. */
	@Test
	void vinculoExigeJogoPublicado() throws Exception {
		var jogador = auth("gprog_publicado");
		var criador = auth("gprog_admin");
		MvcResult submitted = mockMvc.perform(post("/games")
				.header("X-Session-Token", criador.token())
				.header("Idempotency-Key", "gprog-submit-pendente")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"title", "Pendente", "url", "https://8.8.8.8/gprog-pendente"))))
			.andExpect(status().isOk())
			.andReturn();
		String pendente = objectMapper.readTree(submitted.getResponse().getContentAsString()).get("id").asText();

		mockMvc.perform(put("/games/" + pendente + "/vinculo").header("X-Session-Token", jogador.token()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("GAME_NOT_PUBLISHED"));

		String gameId = publicar("Some depois", "https://8.8.8.8/gprog-some");
		vincular(gameId, jogador.token());
		mockMvc.perform(post("/admin/games/" + gameId + "/suspend")
				.header("X-Session-Token", criador.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("note", "fora do ar"))))
			.andExpect(status().isOk());
		mockMvc.perform(get("/games/vinculados").header("X-Session-Token", jogador.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == '" + gameId + "')]").isEmpty());
	}

	/** Sem sessão ninguém lê nem grava progresso (é dado de conta). */
	@Test
	void exigeSessao() throws Exception {
		mockMvc.perform(get("/games/game_wordle/progresso")).andExpect(status().isUnauthorized());
		mockMvc.perform(put("/games/game_wordle/progresso").contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("state", "{}"))))
			.andExpect(status().isUnauthorized());
		mockMvc.perform(get("/games/vinculados")).andExpect(status().isUnauthorized());
		mockMvc.perform(put("/games/game_wordle/vinculo")).andExpect(status().isUnauthorized());
		mockMvc.perform(delete("/games/game_wordle/vinculo")).andExpect(status().isUnauthorized());
	}
}
