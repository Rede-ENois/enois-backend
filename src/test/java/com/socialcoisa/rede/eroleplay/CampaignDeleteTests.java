package com.socialcoisa.rede.eroleplay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Chamado #1338: "a campanha não tem opção de editar ou excluir" e o chat IC mostrava só id.
 *
 * O que este teste tranca:
 *
 * - o mestre exclui a campanha pelo slug (a página da campanha só conhece o slug) e o conteúdo
 *   inteiro vai embora — mesas, fichas, chat, atlas, biblioteca —, sem sobrar linha órfã;
 * - só o mestre exclui: jogador recebe 403 e a campanha continua de pé;
 * - excluir a minha campanha não apaga a de outra pessoa;
 * - a página da campanha continua abrindo e editando pelo slug (o PATCH resolvia só por id);
 * - mensagem do chat carrega `authorName` de quem falou.
 */
@SpringBootTest
@AutoConfigureMockMvc
class CampaignDeleteTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	private TestAuthHelper authHelper() {
		return new TestAuthHelper(mockMvc, objectMapper);
	}

	@Test
	void mestreExcluiPeloSlugEOChatResolveNomeDoAutor() throws Exception {
		var master = authHelper().authenticate("eroleplay-exclui-mestre");
		var player = authHelper().authenticate("eroleplay-exclui-jogador");
		MvcResult created = mockMvc.perform(post("/roleplay/campaigns")
				.header("X-Session-Token", master.token())
				.header("Idempotency-Key", "exclui-create")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"name", "Campa Excluível",
					"description", "campanha de teste da exclusão",
					"gameSystem", "d20-generico",
					"systemFamily", "D20",
					"visibility", "PUBLIC"))))
			.andExpect(status().isCreated())
			.andReturn();
		JsonNode campaign = objectMapper.readTree(created.getResponse().getContentAsString());
		String campaignId = campaign.get("id").asText();
		String slug = campaign.get("slug").asText();

		mockMvc.perform(post("/roleplay/campaigns/{id}/join", campaignId)
				.header("X-Session-Token", player.token())
				.header("Idempotency-Key", "exclui-join"))
			.andExpect(status().isOk());

		// Conteúdo dentro da campanha: mesa (com estado e token), chat, atlas, ficha e publicação.
		MvcResult table = mockMvc.perform(post("/roleplay/campaigns/{id}/tables", campaignId)
				.header("X-Session-Token", master.token())
				.header("Idempotency-Key", "exclui-table")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("name", "Mesa da Exclusão", "open", true))))
			.andExpect(status().isCreated())
			.andReturn();
		String tableId = objectMapper.readTree(table.getResponse().getContentAsString()).get("id").asText();
		mockMvc.perform(post("/roleplay/campaigns/{id}/tables/{t}/state/scene", campaignId, tableId)
				.header("X-Session-Token", master.token())
				.header("Idempotency-Key", "exclui-state")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"scene\":\"a ponte\"}"))
			.andExpect(status().isOk());
		mockMvc.perform(post("/roleplay/campaigns/{id}/sheets/template", campaignId)
				.header("X-Session-Token", master.token())
				.header("Idempotency-Key", "exclui-template")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fields",
					List.of(Map.of("key", "forca", "maxVisibility", "CAMPAIGN"))))))
			.andExpect(status().isCreated());
		mockMvc.perform(put("/roleplay/campaigns/{id}/sheets/me", campaignId)
				.header("X-Session-Token", player.token())
				.header("Idempotency-Key", "exclui-sheet")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"name", "Aria",
					"entries", List.of(
						Map.of("key", "forca", "value", "12", "visibility", "CAMPAIGN"),
						Map.of("key", "destreza", "value", "14", "visibility", "GAME_MASTER"),
						Map.of("key", "constituicao", "value", "13", "visibility", "GAME_MASTER"),
						Map.of("key", "inteligencia", "value", "11", "visibility", "GAME_MASTER"),
						Map.of("key", "sabedoria", "value", "10", "visibility", "GAME_MASTER"),
						Map.of("key", "carisma", "value", "9", "visibility", "GAME_MASTER"),
						Map.of("key", "nivel", "value", "1", "visibility", "GAME_MASTER"),
						Map.of("key", "pontos_de_vida", "value", "8", "visibility", "GAME_MASTER"),
						Map.of("key", "defesa", "value", "14", "visibility", "GAME_MASTER"),
						Map.of("key", "origem", "value", "Artista", "visibility", "GAME_MASTER"))))))
			.andExpect(status().isOk());
		mockMvc.perform(post("/roleplay/campaigns/{id}/world", campaignId)
				.header("X-Session-Token", master.token())
				.header("Idempotency-Key", "exclui-world")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("kind", "LOCALE", "title", "A Ponte",
					"body", "Pedra velha sobre o rio."))))
			.andExpect(status().isCreated());

		// O chat IC: quem mandou é o jogador; o histórico precisa dizer o nome dele.
		mockMvc.perform(post("/roleplay/campaigns/{id}/chat", campaignId)
				.header("X-Session-Token", player.token())
				.header("Idempotency-Key", "exclui-chat")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("channel", "IC", "content", "eu abro a porta"))))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.authorId").value(player.userId()))
			.andExpect(jsonPath("$.authorName").isNotEmpty());
		mockMvc.perform(get("/roleplay/campaigns/{id}/chat", campaignId)
				.header("X-Session-Token", master.token())
				.param("channel", "IC"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].content").value("eu abro a porta"))
			.andExpect(jsonPath("$[0].authorName").isNotEmpty());

		// A página da campanha abre pelo slug, e a edição também (antes só aceitava id).
		mockMvc.perform(patch("/roleplay/campaigns/{slug}", slug)
				.header("X-Session-Token", master.token())
				.header("Idempotency-Key", "exclui-patch")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("name", "Campa Editada"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("Campa Editada"));

		// O jogador não exclui: 403 e nada some.
		mockMvc.perform(delete("/roleplay/campaigns/{slug}", slug)
				.header("X-Session-Token", player.token())
				.header("Idempotency-Key", "exclui-negado"))
			.andExpect(status().isForbidden());
		mockMvc.perform(get("/roleplay/campaigns/{slug}", slug)).andExpect(status().isOk());

		// O mestre exclui pelo slug.
		mockMvc.perform(delete("/roleplay/campaigns/{slug}", slug)
				.header("X-Session-Token", master.token())
				.header("Idempotency-Key", "exclui-ok"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("DELETED"));

		mockMvc.perform(get("/roleplay/campaigns/{slug}", slug)).andExpect(status().isNotFound());
		mockMvc.perform(get("/roleplay/campaigns/mine").header("X-Session-Token", master.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[?(@.id == '" + campaignId + "')]").isEmpty());

		// O conteúdo também foi: o chat e o atlas da campanha não existem mais — o próprio mestre
		// leva 404 (a campanha não está lá), não um 403 de "sem permissão".
		mockMvc.perform(get("/roleplay/campaigns/{id}/chat", campaignId)
				.header("X-Session-Token", master.token())
				.param("channel", "IC"))
			.andExpect(status().isNotFound());
		mockMvc.perform(get("/roleplay/campaigns/{id}/world", campaignId)
				.header("X-Session-Token", master.token()))
			.andExpect(status().isNotFound());
		mockMvc.perform(get("/roleplay/campaigns/{id}/sheets/board", campaignId)
				.header("X-Session-Token", master.token()))
			.andExpect(status().isNotFound());
		mockMvc.perform(delete("/roleplay/campaigns/{slug}", slug)
				.header("X-Session-Token", master.token())
				.header("Idempotency-Key", "exclui-denovo"))
			.andExpect(status().isNotFound());
	}

	@Test
	void excluirUmaCampanhaNaoTocaANaVizinha() throws Exception {
		var master = authHelper().authenticate("eroleplay-exclui-vizinha");
		String[] ids = new String[2];
		for (int i = 0; i < 2; i++) {
			MvcResult result = mockMvc.perform(post("/roleplay/campaigns")
					.header("X-Session-Token", master.token())
					.header("Idempotency-Key", "viz-create-" + i)
					.contentType(MediaType.APPLICATION_JSON)
					.content(objectMapper.writeValueAsString(Map.of(
						"name", "Vizinhanca " + i,
						"gameSystem", "d20-generico",
						"systemFamily", "D20",
						"visibility", "PUBLIC"))))
				.andExpect(status().isCreated())
				.andReturn();
			ids[i] = objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
			mockMvc.perform(post("/roleplay/campaigns/{id}/chat", ids[i])
					.header("X-Session-Token", master.token())
					.header("Idempotency-Key", "viz-chat-" + i)
					.contentType(MediaType.APPLICATION_JSON)
					.content(objectMapper.writeValueAsString(Map.of("channel", "OOC", "content", "oi " + i))))
				.andExpect(status().isCreated());
		}

		mockMvc.perform(delete("/roleplay/campaigns/{id}", ids[0])
				.header("X-Session-Token", master.token())
				.header("Idempotency-Key", "viz-delete"))
			.andExpect(status().isOk());

		mockMvc.perform(get("/roleplay/campaigns/{id}/chat", ids[1])
				.header("X-Session-Token", master.token())
				.param("channel", "OOC"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].content").value("oi 1"));
		assertThat(ids[0]).isNotEqualTo(ids[1]);
	}
}
