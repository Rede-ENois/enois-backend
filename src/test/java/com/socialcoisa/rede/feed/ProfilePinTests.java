package com.socialcoisa.rede.feed;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;


import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.ObjectMapper;

/**
 * Post fixado no topo do perfil (#1139 do app): um só por pessoa, fixado e desafixado pela própria
 * pessoa, e o `GET /users/{username}/posts` o entrega em primeiro lugar, marcado com `pinned`.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ProfilePinTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private UserProfileRepository profiles;

	private TestAuthHelper authHelper() {
		return new TestAuthHelper(mockMvc, objectMapper);
	}

	private String usernameOf(TestAuthHelper.AuthSession sessao) {
		return profiles.findById(sessao.userId()).orElseThrow().username();
	}

	private String publish(TestAuthHelper.AuthSession autor, String text, String key) throws Exception {
		return publicar(autor, Map.of("type", "INSIGHT", "content", text, "topic", "TECNOLOGIA"), key);
	}

	private String publicar(TestAuthHelper.AuthSession autor, Map<String, Object> corpo, String key) throws Exception {
		MvcResult result = mockMvc.perform(post("/feed/posts")
				.header("X-Session-Token", autor.token())
				.header("Idempotency-Key", key)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(corpo)))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
	}

	private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder pin(
			TestAuthHelper.AuthSession quem, String username, String postId, String key) {
		return post("/users/" + username + "/pin")
			.header("X-Session-Token", quem.token())
			.header("Idempotency-Key", key)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"postId\":\"" + postId + "\"}");
	}

	@Test
	void fixaUmSoNaPropriaPublicacaoEEleAbreOPerfil() throws Exception {
		var dona = authHelper().authenticate("ppin-dona");
		var outra = authHelper().authenticate("ppin-outra");
		String username = usernameOf(dona);
		String postAntigo = publish(dona, "publicacao antiga", "ppin-post-a");
		String postNovo = publish(dona, "publicacao nova", "ppin-post-b");
		String deOutra = publish(outra, "de outra pessoa", "ppin-post-outra");

		// Fixa a ANTIGA (a que nao estaria no topo cronologico).
		mockMvc.perform(pin(dona, username, postAntigo, "ppin-pin-a"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(postAntigo))
			.andExpect(jsonPath("$.pinned").value(true));

		mockMvc.perform(get("/users/" + username + "/pin").header("X-Session-Token", dona.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(postAntigo));

		// Visitante (sem sessao) ve o mesmo perfil com o fixado abrindo a lista.
		mockMvc.perform(get("/users/" + username + "/posts").header("X-Session-Token", dona.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[0].id").value(postAntigo))
			.andExpect(jsonPath("$.items[0].pinned").value(true))
			.andExpect(jsonPath("$.items[1].id").value(postNovo))
			.andExpect(jsonPath("$.items[1].pinned").value(false));

		// Fixar OUTRO substitui o anterior.
		mockMvc.perform(pin(dona, username, postNovo, "ppin-pin-b")).andExpect(status().isOk());
		mockMvc.perform(get("/users/" + username + "/pin").header("X-Session-Token", dona.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(postNovo));

		// Publicacao de outra pessoa nao e fixavel, e o @ de outra pessoa tambem nao.
		mockMvc.perform(pin(dona, username, deOutra, "ppin-pin-outra"))
			.andExpect(status().isForbidden());
		mockMvc.perform(pin(dona, usernameOf(outra), postAntigo, "ppin-pin-alheio"))
			.andExpect(status().isForbidden());
		mockMvc.perform(pin(dona, username, "nao-existe", "ppin-pin-fantasma"))
			.andExpect(status().isNotFound());

		// Uma publicacao que nao aparece no perfil — artigo do blog — nao vai pro topo dele.
		String artigo = publicar(dona, Map.of("type", "BLOG", "articleBody", "texto do artigo",
			"content", "um artigo", "topic", "TECNOLOGIA"), "ppin-artigo");
		mockMvc.perform(pin(dona, username, artigo, "ppin-pin-artigo"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("POST_NOT_PINNABLE"));

		// Desafixar devolve o perfil a ordem cronologica; sem fixado, o GET /pin e 204 (leitura boa).
		mockMvc.perform(delete("/users/" + username + "/pin")
				.header("X-Session-Token", dona.token())
				.header("Idempotency-Key", "ppin-unpin"))
			.andExpect(status().isOk());
		mockMvc.perform(get("/users/" + username + "/pin").header("X-Session-Token", dona.token()))
			.andExpect(status().isNoContent())
			.andExpect(content().string(""));
		mockMvc.perform(get("/users/" + username + "/posts"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[?(@.id == '" + artigo + "')]").isEmpty())
			.andExpect(jsonPath("$.items[0].id").value(postNovo))
			.andExpect(jsonPath("$.items[0].authorId").value(dona.userId()))
			.andExpect(jsonPath("$.items[0].pinned").value(false));
	}
}