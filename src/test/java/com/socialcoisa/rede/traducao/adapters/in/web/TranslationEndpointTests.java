package com.socialcoisa.rede.traducao.adapters.in.web;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.socialcoisa.rede.traducao.adapters.out.LibreTranslateClient;

import tools.jackson.databind.ObjectMapper;

/**
 * A rota pública de tradução respeita a visibilidade do post, chama o motor uma vez e serve o
 * cache depois; o bloco de código volta intacto.
 */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
class TranslationEndpointTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private LibreTranslateClient engine;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
		when(engine.available()).thenReturn(true);
		when(engine.translate(anyString(), anyString(), anyString()))
			.thenAnswer(call -> "Traduzido: " + call.getArgument(0));
	}

	private String publish(String token, String content) throws Exception {
		MvcResult result = mockMvc.perform(post("/feed/posts")
				.header("X-Session-Token", token)
				.header("X-Client-Origin", "https://enois.ia.br")
				.header("Idempotency-Key", "traducao-" + Math.abs(content.hashCode()))
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"topic", "TECNOLOGIA",
					"type", "INSIGHT",
					"content", content,
					"tags", List.of(),
					"mediaIds", List.of()))))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
	}

	@Test
	void traduzPostPublicoAnonimoComCodigoPreservadoEServeCache() throws Exception {
		var author = auth.authenticate("trad_endpoint_author");
		String code = "```java\npublic class Ola { String texto = \"Hello\"; }\n```";
		String postId = publish(author.token(), "Hello world, this is an example.\n\n" + code);

		mockMvc.perform(get("/feed/posts/" + postId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.language").value("en"));

		mockMvc.perform(post("/feed/posts/" + postId + "/translations")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"targetLanguage\":\"pt-BR\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.postId").value(postId))
			.andExpect(jsonPath("$.sourceLanguage").value("en"))
			.andExpect(jsonPath("$.targetLanguage").value("pt-BR"))
			.andExpect(jsonPath("$.cached").value(false))
			.andExpect(jsonPath("$.content").value(org.hamcrest.Matchers.containsString("Traduzido:")))
			.andExpect(jsonPath("$.content").value(org.hamcrest.Matchers.containsString("public class Ola")))
			.andExpect(jsonPath("$.content").value(org.hamcrest.Matchers.containsString("```java")));

		mockMvc.perform(post("/feed/posts/" + postId + "/translations")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"targetLanguage\":\"pt-BR\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.cached").value(true))
			.andExpect(jsonPath("$.content").value(org.hamcrest.Matchers.containsString("public class Ola")));

		verify(engine, times(1)).translate(anyString(), anyString(), anyString());
	}

	@Test
	void postInexistenteOuDestinoInvalidoSaoRecusadosMesmoComMotorLigado() throws Exception {
		mockMvc.perform(post("/feed/posts/nao-existe/translations")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"targetLanguage\":\"pt-BR\"}"))
			.andExpect(status().isNotFound());

		var author = auth.authenticate("trad_endpoint_invalid");
		String postId = publish(author.token(), "Hello world, this is an example.");
		mockMvc.perform(post("/feed/posts/" + postId + "/translations")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"targetLanguage\":\"fr\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_TARGET_LANGUAGE"));
		verify(engine, never()).translate(anyString(), anyString(), anyString());
	}
}
