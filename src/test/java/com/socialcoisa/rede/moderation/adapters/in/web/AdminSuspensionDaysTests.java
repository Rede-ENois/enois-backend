package com.socialcoisa.rede.moderation.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.moderation.application.SuspensionExpiryWorker;
import com.socialcoisa.rede.moderation.application.TransparenciaSancaoService;
import com.socialcoisa.rede.moderation.application.port.out.SanctionRepository;
import com.socialcoisa.rede.moderation.domain.UserSanction;
import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.socialcoisa.rede.shared.web.TestDatabase;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Suspensão direta do painel administrativo com duração escolhida (7 ou 30 dias). O contrato do
 * design system manda {@code {type:"BAN", days}} para suspensão; o backend também aceita
 * {@code SUSPENDED} com {@code days}. O prazo efetivo precisa ser persistido e respeitado pelo
 * worker, sem transformar a suspensão em banimento definitivo.
 */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
class AdminSuspensionDaysTests {

	private static final String REASON = "Conduta repetida contra as diretrizes da comunidade.";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private SanctionRepository sanctions;

	@Autowired
	private SuspensionExpiryWorker expiry;

	@Autowired
	private TransparenciaSancaoService transparencia;

	@DynamicPropertySource
	static void props(DynamicPropertyRegistry registry) {
		registry.add("rede.moderation.automation.enabled", () -> "false");
		registry.add("MODERATION_AUTOMATION_ENABLED", () -> "false");
	}

	@Test
	void suspensaoDe30DiasPersisteEPreservaOPrazoNoHistorico() throws Exception {
		var admin = admin("sdur_admin30");
		var target = auth().authenticate("sdur_alvo30");

		mockMvc.perform(post("/admin/moderation/users/sdur-alvo30/sanction")
				.header("X-Session-Token", admin.token())
				.header("Idempotency-Key", "sdur-30")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"type", "SUSPENDED", "days", 30, "reason", REASON))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.type").value("SUSPENDED"))
			.andExpect(jsonPath("$.status").value("ACTIVE"));

		assertThat(one("select type from user_sanctions where user_id = ? and status = 'ACTIVE'", target.userId()))
			.isEqualTo("SUSPENDED");
		assertThat(oneInt("select duration_days from user_sanctions where user_id = ? and status = 'ACTIVE'",
			target.userId())).isEqualTo(30);

		MvcResult history = mockMvc.perform(get("/admin/moderation/users/sdur-alvo30/summary")
				.header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.activeSanction.type").value("SUSPENDED"))
			.andReturn();
		JsonNode active = objectMapper.readTree(history.getResponse().getContentAsString()).get("activeSanction");
		Instant createdAt = Instant.parse(active.get("createdAt").asText());
		Instant dueAt = Instant.parse(active.get("dueAt").asText());
		assertThat(Duration.between(createdAt, dueAt)).isEqualTo(Duration.ofDays(30));

		var decisao = transparencia.decisoesDoTitular(target.userId()).stream()
			.filter(item -> "ACTIVE".equals(item.status())).findFirst().orElseThrow();
		assertThat(decisao.deadline().kind()).isEqualTo("APPEAL");
		assertThat(Instant.parse(decisao.deadline().at())).isEqualTo(createdAt.plus(Duration.ofDays(30)));

		// Sessão derrubada imediatamente, como em qualquer suspensão.
		mockMvc.perform(get("/auth/me").header("X-Session-Token", target.token()))
			.andExpect(status().isUnauthorized());
	}

	@Test
	void contratoDoPainelComBanEDiasViraSuspensaoNaoBanimentoDefinitivo() throws Exception {
		var admin = admin("sdur_adminlegacy");
		var target = auth().authenticate("sdur_alvolegacy");

		mockMvc.perform(post("/admin/moderation/users/sdur-alvolegacy/sanction")
				.header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"type", "BAN", "days", 7, "reason", REASON))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.type").value("SUSPENDED"));

		assertThat(one("select type from user_sanctions where user_id = ? and status = 'ACTIVE'", target.userId()))
			.isEqualTo("SUSPENDED");
		assertThat(oneInt("select duration_days from user_sanctions where user_id = ? and status = 'ACTIVE'",
			target.userId())).isEqualTo(7);
	}

	@Test
	void banSemDiasContinuaDefinitivoEDiasInvalidosSaoRecusados() throws Exception {
		var admin = admin("sdur_adminval");
		var target = auth().authenticate("sdur_alvoval");

		mockMvc.perform(post("/admin/moderation/users/sdur-alvoval/sanction")
				.header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"type", "BAN", "reason", REASON))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.type").value("BAN"));
		assertThat(oneInt("select duration_days from user_sanctions where user_id = ? and status = 'ACTIVE'",
			target.userId())).isNull();

		var other = auth().authenticate("sdur_alvoval2");
		mockMvc.perform(post("/admin/moderation/users/sdur-alvoval2/sanction")
				.header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"type", "SUSPENDED", "days", 0, "reason", REASON))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_SUSPENSION_DAYS"));
		mockMvc.perform(post("/admin/moderation/users/sdur-alvoval2/sanction")
				.header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"type", "PERMABAN", "days", 7, "reason", REASON))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_SANCTION_TYPE"));
		assertThat(count("select count(*) from user_sanctions where user_id = ?", other.userId())).isZero();
	}

	@Test
	void prazoExplicitoDaSuspensaoValeParaOWorker() throws Exception {
		var alvo = auth().authenticate("sdur_alvoexp");
		String id = "sanc_sdur_exp_" + alvo.userId().replaceAll("[^a-zA-Z0-9]", "");
		sanctions.save(UserSanction.suspended(id, alvo.userId(), "admin:sdur_adminexp",
			"Suspensão de trinta dias aplicada há oito dias.", Instant.now().minus(Duration.ofDays(8)), 30));

		expiry.expireSuspensions();

		assertThat(sanctions.findActiveByUser(alvo.userId()).orElseThrow().type().name()).isEqualTo("SUSPENDED");

		var alvoVencido = auth().authenticate("sdur_alvoexp2");
		String vencidoId = "sanc_sdur_exp2_" + alvoVencido.userId().replaceAll("[^a-zA-Z0-9]", "");
		sanctions.save(UserSanction.suspended(vencidoId, alvoVencido.userId(), "admin:sdur_adminexp",
			"Suspensão de trinta dias aplicada há trinta e um dias.",
			Instant.now().minus(Duration.ofDays(31)), 30));

		expiry.expireSuspensions();

		assertThat(sanctions.findActiveByUser(alvoVencido.userId()).orElseThrow().type().name()).isEqualTo("BAN");
		assertThat(oneInt("select duration_days from user_sanctions where id = ?", vencidoId)).isNull();
	}

	private TestAuthHelper auth() {
		return new TestAuthHelper(mockMvc, objectMapper);
	}

	private TestAuthHelper.AuthSession admin(String name) throws Exception {
		var session = auth().authenticate(name);
		TestDatabase.setAdmin(session.userId());
		return session;
	}

	private String one(String sql, Object... args) {
		return jdbc.queryForObject(sql, String.class, args);
	}

	private Integer oneInt(String sql, Object... args) {
		return jdbc.queryForObject(sql, Integer.class, args);
	}

	private int count(String sql, Object... args) {
		Integer result = jdbc.queryForObject(sql, Integer.class, args);
		return result == null ? 0 : result;
	}
}
