package com.socialcoisa.rede.communityprojects.adapters.in.web;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.socialcoisa.rede.shared.web.TestAuthHelper.AuthSession;

import tools.jackson.databind.ObjectMapper;

/**
 * Edição/exclusão pelo dono, validação de capa e destaque aleatório em banco próprio.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
	"rede.admin.emails=proj_featured_admin@test.com",
	"spring.datasource.url=jdbc:h2:mem:community_project_edit_featured;MODE=MySQL;DB_CLOSE_DELAY=-1",
	"rede.outbox.worker-initial-delay-ms=3600000",
	"rede.outbox.worker-delay-ms=3600000" })
class CommunityProjectEditFeaturedFlowTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Test
	void donoEditaPublicadoComCapaEDestaqueSegueElegibilidade() throws Exception {
		var auth = new TestAuthHelper(mockMvc, objectMapper);
		AuthSession creator = auth.authenticate("proj_edit_creator");
		AuthSession other = auth.authenticate("proj_edit_other");
		AuthSession bystander = auth.authenticate("proj_edit_bystander");
		AuthSession admin = auth.authenticate("proj_featured_admin");
		String username = usernameOf(creator);
		String otherUsername = usernameOf(other);

		// Sem projeto publicado elegível o destaque responde 204.
		mockMvc.perform(get("/community-projects/featured"))
			.andExpect(status().isNoContent());

		// Capa insegura ou longa demais é recusada antes de criar o projeto.
		mockMvc.perform(post("/community-projects")
				.header("X-Session-Token", creator.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(projectPayload("Projeto capa", "javascript:alert(1)"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_URL"));
		mockMvc.perform(post("/community-projects")
				.header("X-Session-Token", creator.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(
					projectPayload("Projeto capa", "https://cdn.exemplo.test/" + "a".repeat(490)))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_URL"));

		String cover = "https://cdn.exemplo.test/capa.png";
		MvcResult created = mockMvc.perform(post("/community-projects")
				.header("X-Session-Token", creator.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(projectPayload("Projeto capa", cover))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("SUBMITTED"))
			.andExpect(jsonPath("$.cover").value(cover))
			.andReturn();
		var createdJson = objectMapper.readTree(created.getResponse().getContentAsString());
		String id = createdJson.get("id").asString();
		String slug = createdJson.get("slug").asString();

		// Ainda não publicado: não aparece no destaque nem para visitante.
		mockMvc.perform(get("/community-projects/featured")).andExpect(status().isNoContent());
		mockMvc.perform(get("/community-projects/" + username + "/" + slug))
			.andExpect(status().isNotFound());

		approve(admin, id);
		MvcResult published = mockMvc.perform(get("/community-projects/" + username + "/" + slug))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PUBLISHED"))
			.andExpect(jsonPath("$.owned").value(false))
			.andReturn();
		String publishedAt = objectMapper.readTree(published.getResponse().getContentAsString())
			.get("publishedAt").asString();

		mockMvc.perform(get("/community-projects/featured"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(id))
			.andExpect(jsonPath("$.username").value(username))
			.andExpect(jsonPath("$.slug").value(slug))
			.andExpect(jsonPath("$.title").value("Projeto capa"))
			.andExpect(jsonPath("$.cover").value(cover))
			.andExpect(jsonPath("$.owned").value(false));
		mockMvc.perform(get("/community-projects/featured")
				.header("X-Session-Token", creator.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.owned").value(true));

		// Só o dono edita ou exclui.
		mockMvc.perform(patch("/community-projects/" + id)
				.header("X-Session-Token", other.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(projectPayload("Tentativa alheia", cover))))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("NOT_AUTHORIZED"));
		mockMvc.perform(delete("/community-projects/" + id)
				.header("X-Session-Token", other.token()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("NOT_AUTHORIZED"));

		// Capa inválida na edição preserva o projeto publicado.
		mockMvc.perform(patch("/community-projects/" + id)
				.header("X-Session-Token", creator.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(projectPayload("Projeto alterado", "data:image/png;base64,AAAA"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_URL"));
		mockMvc.perform(get("/community-projects/" + username + "/" + slug))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.title").value("Projeto capa"))
			.andExpect(jsonPath("$.cover").value(cover));

		// Editar publicado continua publicado e sem nova moderação; publishedAt não muda.
		String newCover = "https://cdn.exemplo.test/capa-2.png";
		mockMvc.perform(patch("/community-projects/" + id)
				.header("X-Session-Token", creator.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(projectPayload("Projeto editado", newCover))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PUBLISHED"))
			.andExpect(jsonPath("$.title").value("Projeto editado"))
			.andExpect(jsonPath("$.cover").value(newCover))
			.andExpect(jsonPath("$.publishedAt").value(publishedAt));
		mockMvc.perform(get("/community-projects/" + username + "/" + slug))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.title").value("Projeto editado"))
			.andExpect(jsonPath("$.cover").value(newCover));
		mockMvc.perform(get("/community-projects/featured"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(id))
			.andExpect(jsonPath("$.title").value("Projeto editado"))
			.andExpect(jsonPath("$.cover").value(newCover));

		// Limpar a capa é permitido (campo opcional).
		Map<String, Object> withoutCover = projectPayload("Projeto editado", null);
		mockMvc.perform(patch("/community-projects/" + id)
				.header("X-Session-Token", creator.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(withoutCover)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PUBLISHED"))
			.andExpect(jsonPath("$.cover").value(nullValue()));

		// Criador banido sai do destaque.
		mockMvc.perform(post("/admin/users/" + username + "/sanction")
				.header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"type", "BAN", "reason", "Conta de teste banida no fluxo de destaque."))))
			.andExpect(status().isOk());
		mockMvc.perform(get("/community-projects/featured")).andExpect(status().isNoContent());
		mockMvc.perform(get("/community-projects/" + username + "/" + slug))
			.andExpect(status().isNotFound());

		// Projeto de outra pessoa aparece no destaque e só o dono consegue apagar.
		MvcResult secondCreated = mockMvc.perform(post("/community-projects")
				.header("X-Session-Token", other.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(projectPayload("Outro projeto", "https://cdn.exemplo.test/outro.png"))))
			.andExpect(status().isOk())
			.andReturn();
		var secondJson = objectMapper.readTree(secondCreated.getResponse().getContentAsString());
		String secondId = secondJson.get("id").asString();
		String secondSlug = secondJson.get("slug").asString();
		approve(admin, secondId);

		mockMvc.perform(get("/community-projects/featured"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(secondId))
			.andExpect(jsonPath("$.username").value(otherUsername));
		mockMvc.perform(delete("/community-projects/" + secondId)
				.header("X-Session-Token", bystander.token()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("NOT_AUTHORIZED"));
		mockMvc.perform(delete("/community-projects/" + secondId)
				.header("X-Session-Token", other.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(secondId))
			.andExpect(jsonPath("$.status").value("DELETED"));

		mockMvc.perform(get("/community-projects/featured")).andExpect(status().isNoContent());
		mockMvc.perform(get("/community-projects/" + otherUsername + "/" + secondSlug))
			.andExpect(status().isNotFound());
	}

	private void approve(AuthSession admin, String id) throws Exception {
		mockMvc.perform(post("/moderation/community-projects/" + id + "/approve")
				.header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"note\":\"ok\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PUBLISHED"));
	}

	private String usernameOf(AuthSession session) throws Exception {
		MvcResult me = mockMvc.perform(get("/me").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andReturn();
		return objectMapper.readTree(me.getResponse().getContentAsString()).get("username").asString();
	}

	private static Map<String, Object> projectPayload(String title, String cover) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("title", title);
		body.put("description", "Descrição pública do projeto.");
		body.put("shortDescription", "Resumo do projeto");
		body.put("cover", cover);
		body.put("url", "https://exemplo.test/projeto");
		body.put("repoUrl", "https://github.com/exemplo/projeto");
		body.put("tags", "react,teste");
		body.put("category", "WEB");
		return body;
	}
}
