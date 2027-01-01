package com.socialcoisa.rede.preferences.adapters.in.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.ObjectMapper;

/** A preferência de tradução automática é opt-in, parcial e preservada nas demais escritas. */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
class TraducaoPreferenceTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
	}

	@Test
	void desligadaPorPadraoEPersisteComIdiomaPreferido() throws Exception {
		var session = auth.authenticate("pref_traducao");

		mockMvc.perform(get("/me/preferences").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.autoTranslatePosts").value(false))
			.andExpect(jsonPath("$.preferredLocale").doesNotExist());

		mockMvc.perform(put("/me/preferences")
				.header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"autoTranslatePosts", true,
					"preferredLocale", "en"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.autoTranslatePosts").value(true))
			.andExpect(jsonPath("$.preferredLocale").value("en"));

		// Atualização parcial de outra preferência não desliga a tradução automática.
		mockMvc.perform(put("/me/preferences")
				.header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("likedTopics", java.util.List.of("TECNOLOGIA")))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.autoTranslatePosts").value(true))
			.andExpect(jsonPath("$.preferredLocale").value("en"));

		// Trocar o tema grava a mesma linha e não pode apagar a escolha de tradução.
		mockMvc.perform(put("/me/theme").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content("{\"theme\":\"terminal\"}"))
			.andExpect(status().isNoContent());

		mockMvc.perform(get("/me/preferences").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.autoTranslatePosts").value(true))
			.andExpect(jsonPath("$.preferredLocale").value("en"));
	}

	@Test
	void idiomaNormalizadoEInvalidado() throws Exception {
		var session = auth.authenticate("pref_traducao_locale");

		mockMvc.perform(put("/me/preferences")
				.header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("preferredLocale", "pt"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.preferredLocale").value("pt-BR"));

		mockMvc.perform(put("/me/preferences")
				.header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("preferredLocale", "fr"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_LOCALE"));

		// Vazio limpa a escolha e volta a detectar o idioma no aparelho.
		mockMvc.perform(put("/me/preferences")
				.header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("preferredLocale", ""))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.preferredLocale").doesNotExist());
	}
}
