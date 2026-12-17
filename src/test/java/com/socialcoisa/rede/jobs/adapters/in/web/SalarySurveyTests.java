package com.socialcoisa.rede.jobs.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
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
 * Régua contínua de cargos e salários (#1402): quem tem perfil profissional responde cargo,
 * senioridade, salário e data de referência, e pode atualizar; o relatório mensal agrega por cargo
 * e senioridade e esconde qualquer recorte com menos de três respostas.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SalarySurveyTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
	}

	private Map<String, Object> answer(String role, String level, long salary, LocalDate referenceAt) {
		return Map.of("role", role, "level", level, "salary", salary, "referenceAt", referenceAt.toString());
	}

	private JsonNode submit(TestAuthHelper.AuthSession who, String role, String level, long salary,
			LocalDate referenceAt) throws Exception {
		MvcResult result = mockMvc.perform(put("/jobs/salary-survey").header("X-Session-Token", who.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(answer(role, level, salary, referenceAt))))
			.andExpect(status().isOk()).andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString());
	}

	@Test
	void quemRespondeVeAPropriaRespostaEOTamanhoDaRegua() throws Exception {
		var person = auth.authenticate("salary_answer_1");
		auth.activateProfessional(person);
		mockMvc.perform(get("/jobs/salary-survey").header("X-Session-Token", person.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.answer").doesNotExist())
			.andExpect(jsonPath("$.total").value(0));

		JsonNode state = submit(person, "Pessoa desenvolvedora backend", "SENIOR", 9000,
			LocalDate.now().minusDays(5));
		assertThat(state.get("answer").get("role").asText()).isEqualTo("Pessoa desenvolvedora backend");
		assertThat(state.get("answer").get("level").asText()).isEqualTo("SENIOR");
		assertThat(state.get("answer").get("salaryMf").asLong()).isEqualTo(9_000_000L);

		// Responder de novo substitui: é uma resposta por pessoa, com o estado de hoje.
		submit(person, "Pessoa desenvolvedora backend", "LEAD", 12000, LocalDate.now().minusDays(1));
		mockMvc.perform(get("/jobs/salary-survey").header("X-Session-Token", person.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.answer.level").value("LEAD"))
			.andExpect(jsonPath("$.answer.salaryMf").value(12_000_000))
			.andExpect(jsonPath("$.total").value(1));
	}

	@Test
	void responderExigePerfilProfissionalEValoresPlausiveis() throws Exception {
		var person = auth.authenticate("salary_rules_1");
		mockMvc.perform(get("/jobs/salary-survey").header("X-Session-Token", person.token()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("NO_ACTIVE_CORPORATE_PROFILE"));
		auth.activateProfessional(person);

		mockMvc.perform(put("/jobs/salary-survey").header("X-Session-Token", person.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(answer("X", "SENIOR", 9000, LocalDate.now()))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_ROLE"));
		mockMvc.perform(put("/jobs/salary-survey").header("X-Session-Token", person.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(answer("Pessoa desenvolvedora", "PLENO", 9000,
					LocalDate.now()))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_LEVEL"));
		mockMvc.perform(put("/jobs/salary-survey").header("X-Session-Token", person.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(answer("Pessoa desenvolvedora", "MID", 0, LocalDate.now()))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_SALARY"));
		mockMvc.perform(put("/jobs/salary-survey").header("X-Session-Token", person.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(answer("Pessoa desenvolvedora", "MID", 9000,
					LocalDate.now().plusDays(1)))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REFERENCE_DATE"));

		// Sem sessão não há de quem é a resposta.
		mockMvc.perform(get("/jobs/salary-survey")).andExpect(status().isUnauthorized());
	}

	@Test
	void oRelatorioSoMostraRecortesComPeloMenosTresRespostas() throws Exception {
		LocalDate reference = LocalDate.now().minusDays(3);
		var a = auth.authenticate("salary_report_a");
		var b = auth.authenticate("salary_report_b");
		var c = auth.authenticate("salary_report_c");
		var d = auth.authenticate("salary_report_d");
		var e = auth.authenticate("salary_report_e");
		var f = auth.authenticate("salary_report_f");
		for (var person : java.util.List.of(a, b, c, d, e, f)) {
			auth.activateProfessional(person);
		}
		// O banco dos testes é o mesmo entre as classes: a categoria é própria, para a contagem
		// deste teste não depender de quem mais respondeu no mesmo dia.
		String role = "Fiscal da régua";
		submit(a, role, "SENIOR", 8000, reference);
		submit(b, role, "SENIOR", 10000, reference);
		submit(c, role, "SENIOR", 12000, reference);
		submit(d, role, "JUNIOR", 3000, reference);
		submit(e, role, "JUNIOR", 4000, reference);
		submit(f, role, "JUNIOR", 5000, reference);

		MvcResult report = mockMvc.perform(get("/jobs/salary-survey/relatorio")).andExpect(status().isOk())
			.andReturn();
		JsonNode rows = objectMapper.readTree(report.getResponse().getContentAsString()).get("rows");
		assertThat(rows).hasSize(3);
		// Por cargo, a linha "ALL" (todas as senioridades do cargo) vem antes das de cada senioridade.
		JsonNode senior = rows.get(2);
		assertThat(senior.get("role").asText()).isEqualTo(role);
		assertThat(senior.get("level").asText()).isEqualTo("SENIOR");
		assertThat(senior.get("responses").asInt()).isEqualTo(3);
		assertThat(senior.get("minSalaryMf").asLong()).isEqualTo(8_000_000L);
		assertThat(senior.get("medianaMf").asLong()).isEqualTo(10_000_000L);
		assertThat(senior.get("maxSalaryMf").asLong()).isEqualTo(12_000_000L);
		JsonNode total = rows.get(0);
		assertThat(total.get("role").asText()).isEqualTo(role);
		assertThat(total.get("level").asText()).isEqualTo("ALL");
		assertThat(total.get("responses").asInt()).isEqualTo(6);

		// Um mês sem respostas: nenhuma linha.
		mockMvc.perform(get("/jobs/salary-survey/relatorio").param("ano", "2020").param("mes", "1"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.responses").value(0))
			.andExpect(jsonPath("$.rows.length()").value(0));
		// Um mês que ainda não chegou não tem relatório.
		mockMvc.perform(get("/jobs/salary-survey/relatorio").param("ano", "2099").param("mes", "1"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_PERIOD"));
	}
}
