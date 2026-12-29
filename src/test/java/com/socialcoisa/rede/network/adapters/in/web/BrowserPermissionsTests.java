package com.socialcoisa.rede.network.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Etapa D da rede cooperativa: Security Plane do nó BROWSER.
 *
 * <p>O que fica travado aqui: permissão temporária expira; capability e consentimento são
 * pré-requisitos mas nunca viram permissão sozinhos; concessão nova supera a anterior e bloqueia
 * rollback de geração; replay de nonce e permissão revogada/expirada são recusados; revogar o
 * dispositivo ou desligar consentimento derruba permissões em cascata; outro dono não enxerga nem
 * opera o dispositivo; e as rotas públicas do dispositivo exigem credencial bearer curta.</p>
 */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
class BrowserPermissionsTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
		limpar();
	}

	@AfterEach
	void tearDown() {
		limpar();
	}

	private void limpar() {
		jdbc.update("delete from network_browser_permission_uses");
		jdbc.update("delete from network_browser_permissions");
		jdbc.update("delete from network_browser_credentials");
		jdbc.update("delete from network_browser_challenges");
		jdbc.update("delete from network_tasks");
		jdbc.update("delete from network_node_keys");
		jdbc.update("delete from network_provision_tokens");
		jdbc.update("delete from network_nodes");
	}

	private record Device(String nodeId, String token, KeyPair keys) {
	}

	private Device register(String sessionToken, String displayName, Map<String, Object> limits,
			Map<String, Boolean> capabilities) throws Exception {
		KeyPair keys = newP256();
		JsonNode challenge = createChallenge(keys);
		Map<String, Object> body = registerBody(keys, challenge, displayName, limits, capabilities);
		MvcResult result = mockMvc
			.perform(post("/network/browser-nodes").header("X-Session-Token", sessionToken)
				.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
			.andExpect(status().isOk())
			.andReturn();
		JsonNode registered = objectMapper.readTree(result.getResponse().getContentAsString());
		return new Device(registered.get("nodeId").asString(), registered.get("credential").get("token").asString(),
			keys);
	}

	private JsonNode createChallenge(KeyPair keys) throws Exception {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("purpose", "REGISTER");
		body.put("publicKey", publicJwk(keys));
		MvcResult result = mockMvc
			.perform(post("/network/browser-nodes/challenge").contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(body)))
			.andExpect(status().isOk())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString());
	}

	private Map<String, Object> registerBody(KeyPair keys, JsonNode challenge, String displayName,
			Map<String, Object> limits, Map<String, Boolean> capabilities) throws Exception {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("displayName", displayName);
		body.put("publicKey", publicJwk(keys));
		body.put("challengeId", challenge.get("challengeId").asString());
		body.put("signature", sign(keys, challenge.get("payload").asString()));
		body.put("runtimeVersion", "0.2.0");
		body.put("limits", limits);
		body.put("capabilities", capabilities);
		return body;
	}

	private static Map<String, Object> limits(int storageMb, int bandwidthMbps, boolean processingEnabled,
			boolean storageEnabled) {
		Map<String, Object> limits = new LinkedHashMap<>();
		limits.put("storageMb", storageMb);
		limits.put("bandwidthMbps", bandwidthMbps);
		limits.put("processingEnabled", processingEnabled);
		limits.put("storageEnabled", storageEnabled);
		return limits;
	}

	private static Map<String, Boolean> allCapabilities() {
		Map<String, Boolean> capabilities = new LinkedHashMap<>();
		capabilities.put("webCrypto", true);
		capabilities.put("indexedDb", true);
		capabilities.put("opfs", false);
		capabilities.put("webRtc", false);
		capabilities.put("webWorker", true);
		capabilities.put("wasm", false);
		return capabilities;
	}

	private ResultActions postGrant(String sessionToken, String nodeId, Map<String, Object> body) throws Exception {
		return mockMvc.perform(post("/network/browser-nodes/" + nodeId + "/permissions")
			.header("X-Session-Token", sessionToken)
			.contentType(MediaType.APPLICATION_JSON)
			.content(objectMapper.writeValueAsString(body)));
	}

	private JsonNode grantOk(String sessionToken, String nodeId, String scope, Integer ttlSeconds) throws Exception {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("scope", scope);
		if (ttlSeconds != null) {
			body.put("ttlSeconds", ttlSeconds);
		}
		MvcResult result = postGrant(sessionToken, nodeId, body).andExpect(status().isOk()).andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString());
	}

	private ResultActions consume(String bearerToken, Map<String, Object> body) throws Exception {
		return mockMvc.perform(post("/network/browser-nodes/me/permissions/consume")
			.header("Authorization", "Bearer " + bearerToken)
			.contentType(MediaType.APPLICATION_JSON)
			.content(objectMapper.writeValueAsString(body)));
	}

	private static Map<String, Object> consumeBody(String permissionId, String scope, Long generation,
			String useNonce) {
		Map<String, Object> body = new LinkedHashMap<>();
		if (permissionId != null) {
			body.put("permissionId", permissionId);
		}
		if (scope != null) {
			body.put("scope", scope);
		}
		if (generation != null) {
			body.put("generation", generation);
		}
		if (useNonce != null) {
			body.put("useNonce", useNonce);
		}
		return body;
	}

	@Test
	void permissao_temporaria_expira_e_nao_vira_permissao_permanente() throws Exception {
		var dono = auth.authenticate("browser_perm_expira");
		Device device = register(dono.token(), "Permissao com prazo", limits(256, 10, true, true),
			allCapabilities());

		postGrant(dono.token(), device.nodeId(), Map.of("scope", "EXECUTE_TUDO"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_SCOPE_INVALID"));
		postGrant(dono.token(), device.nodeId(), Map.of("scope", "TASK_EXECUTE", "ttlSeconds", 10))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_TTL_INVALID"));
		postGrant(dono.token(), device.nodeId(), Map.of("scope", "TASK_EXECUTE", "ttlSeconds", 901))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_TTL_INVALID"));

		// Sem ttl explicitamente: padrão de 5 minutos, não permissão eterna.
		JsonNode granted = grantOk(dono.token(), device.nodeId(), "TASK_EXECUTE", null);
		String permissionId = granted.get("id").asString();
		assertThat(granted.get("status").asString()).isEqualTo("ACTIVE");
		assertThat(granted.get("generation").asLong()).isEqualTo(1L);
		assertThat(Duration.between(Instant.parse(granted.get("createdAt").asString()),
			Instant.parse(granted.get("expiresAt").asString())).getSeconds()).isEqualTo(300L);

		consume(device.token(), consumeBody(permissionId, "TASK_EXECUTE", 1L, "use-expira-1"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.permissionId").value(permissionId))
			.andExpect(jsonPath("$.scope").value("TASK_EXECUTE"))
			.andExpect(jsonPath("$.generation").value(1))
			.andExpect(jsonPath("$.serverTime").isNotEmpty());
		assertThat(jdbc.queryForObject(
			"select count(*) from network_browser_permission_uses where permission_id = ?", Integer.class,
			permissionId)).isEqualTo(1);

		// Expiração: a linha continua no banco, mas consumo e listagem mostram EXPIRED.
		jdbc.update("update network_browser_permissions set expires_at = ? where id = ?",
			Timestamp.from(Instant.now().minusSeconds(5)), permissionId);
		mockMvc.perform(get("/network/browser-nodes/" + device.nodeId() + "/permissions")
				.header("X-Session-Token", dono.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].id").value(permissionId))
			.andExpect(jsonPath("$[0].status").value("EXPIRED"));
		consume(device.token(), consumeBody(permissionId, "TASK_EXECUTE", 1L, "use-expira-2"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_EXPIRED"));
		assertThat(jdbc.queryForObject(
			"select count(*) from network_browser_permission_uses where permission_id = ?", Integer.class,
			permissionId)).isEqualTo(1);
	}

	@Test
	void capability_e_consentimento_sao_pre_requisitos_mas_nunca_viram_permissao() throws Exception {
		var dono = auth.authenticate("browser_perm_capability");

		Device semConsentimento = register(dono.token(), "Sem consentimento", limits(256, 10, false, false),
			allCapabilities());
		postGrant(dono.token(), semConsentimento.nodeId(), Map.of("scope", "TASK_EXECUTE"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_CONSENT_REQUIRED"));
		postGrant(dono.token(), semConsentimento.nodeId(), Map.of("scope", "STORAGE_STORE"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_CONSENT_REQUIRED"));

		Map<String, Boolean> semWorker = new LinkedHashMap<>();
		semWorker.put("webCrypto", true);
		Device semCapacidade = register(dono.token(), "Sem webWorker", limits(256, 10, true, true), semWorker);
		postGrant(dono.token(), semCapacidade.nodeId(), Map.of("scope", "TASK_EXECUTE"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_CAPABILITY_MISSING"));
		postGrant(dono.token(), semCapacidade.nodeId(), Map.of("scope", "STORAGE_STORE"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_CAPABILITY_MISSING"));

		Device semCota = register(dono.token(), "Sem cota", limits(0, 10, true, true), allCapabilities());
		postGrant(dono.token(), semCota.nodeId(), Map.of("scope", "STORAGE_STORE"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_CONSENT_REQUIRED"));

		// Dispositivo com tudo ligado e todas as capabilities continua SEM permissão até o dono
		// conceder explicitamente.
		Device completo = register(dono.token(), "Completo", limits(256, 10, true, true), allCapabilities());
		mockMvc.perform(get("/network/browser-nodes/" + completo.nodeId() + "/permissions")
				.header("X-Session-Token", dono.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(0));
		mockMvc.perform(get("/network/browser-nodes/me/permissions")
				.header("Authorization", "Bearer " + completo.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(0));
		assertThat(jdbc.queryForObject("select count(*) from network_browser_permissions where node_id = ?",
			Integer.class, completo.nodeId())).isZero();
		consume(completo.token(), consumeBody("bp_nao_existe", "TASK_EXECUTE", 1L, "use-sem-grant"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_UNKNOWN"));
		consume(completo.token(), consumeBody("bp_nao_existe", "TASK_EXECUTE", 1L, "use-sem-grant"))
			.andExpect(status().isNotFound());

		// Credencial ausente/inválida nas rotas públicas do dispositivo.
		mockMvc.perform(get("/network/browser-nodes/me/permissions"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("BROWSER_CREDENTIAL_INVALID"));
		mockMvc
			.perform(post("/network/browser-nodes/me/permissions/consume")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(
					consumeBody("bp_nao_existe", "TASK_EXECUTE", 1L, "use-sem-bearer"))))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("BROWSER_CREDENTIAL_INVALID"));

		// Só a concessão explícita cria a permissão; a capability não foi promovida sozinha.
		JsonNode granted = grantOk(dono.token(), completo.nodeId(), "TASK_EXECUTE", 60);
		assertThat(granted.get("generation").asLong()).isEqualTo(1L);
		mockMvc.perform(get("/network/browser-nodes/me/permissions")
				.header("Authorization", "Bearer " + completo.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].scope").value("TASK_EXECUTE"));
	}

	@Test
	void nova_concessao_supera_anterior_e_bloqueia_replay_e_rollback() throws Exception {
		var dono = auth.authenticate("browser_perm_replay");
		Device device = register(dono.token(), "Replay", limits(256, 10, true, true), allCapabilities());

		JsonNode first = grantOk(dono.token(), device.nodeId(), "TASK_EXECUTE", 60);
		String firstId = first.get("id").asString();
		consume(device.token(), consumeBody(firstId, "TASK_EXECUTE", 1L, "use-primeiro"))
			.andExpect(status().isOk());

		JsonNode second = grantOk(dono.token(), device.nodeId(), "TASK_EXECUTE", 60);
		String secondId = second.get("id").asString();
		assertThat(second.get("generation").asLong()).isEqualTo(2L);

		mockMvc.perform(get("/network/browser-nodes/" + device.nodeId() + "/permissions")
				.header("X-Session-Token", dono.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == '" + firstId + "')].status").value("SUPERSEDED"))
			.andExpect(jsonPath("$[?(@.id == '" + secondId + "')].status").value("ACTIVE"));

		// Permissão antiga (superada) não volta a valer.
		consume(device.token(), consumeBody(firstId, "TASK_EXECUTE", 1L, "use-antigo"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_STALE"));
		// Geração antiga apontando para a permissão nova: rollback recusado.
		consume(device.token(), consumeBody(secondId, "TASK_EXECUTE", 1L, "use-rollback"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_STALE"));
		// Geração futura também não casa com a permissão atual.
		consume(device.token(), consumeBody(secondId, "TASK_EXECUTE", 3L, "use-futuro"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_STALE"));

		// Escopo errado não consome nem autoriza.
		consume(device.token(), consumeBody(secondId, "STORAGE_STORE", 2L, "use-escopo"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_SCOPE_DENIED"));

		// Uso válido e replay do mesmo nonce na mesma permissão.
		consume(device.token(), consumeBody(secondId, "TASK_EXECUTE", 2L, "use-repetido"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.generation").value(2));
		consume(device.token(), consumeBody(secondId, "TASK_EXECUTE", 2L, "use-repetido"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_REPLAY"));
		// Outro nonce na mesma permissão é outra operação válida.
		consume(device.token(), consumeBody(secondId, "TASK_EXECUTE", 2L, "use-seguinte"))
			.andExpect(status().isOk());

		// Corpo/validação estrita.
		mockMvc
			.perform(post("/network/browser-nodes/me/permissions/consume")
				.header("Authorization", "Bearer " + device.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_REQUIRED"));
		consume(device.token(), consumeBody(null, "TASK_EXECUTE", 2L, "use-a"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_REQUIRED"));
		consume(device.token(), consumeBody(secondId, "TASK_EXECUTE", null, "use-a"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_REQUIRED"));
		consume(device.token(), consumeBody(secondId, "NADA", 2L, "use-a"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_SCOPE_INVALID"));
		consume(device.token(), consumeBody(secondId, "TASK_EXECUTE", 2L, "nonce invalido"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_USE_INVALID"));

		assertThat(jdbc.queryForObject(
			"select count(*) from network_browser_permission_uses where permission_id = ?", Integer.class,
			secondId)).isEqualTo(2);
		assertThat(jdbc.queryForObject(
			"select count(*) from network_browser_permission_uses where permission_id = ?", Integer.class,
			firstId)).isEqualTo(1);
	}

	@Test
	void revogacao_cascatas_e_isolamento_entre_donos() throws Exception {
		var donoA = auth.authenticate("browser_perm_dono_a");
		var donoB = auth.authenticate("browser_perm_dono_b");
		Device deviceA = register(donoA.token(), "Dono A", limits(256, 10, true, true), allCapabilities());
		Device deviceB = register(donoB.token(), "Dono B", limits(256, 10, true, true), allCapabilities());

		// Outro dono não lista, não concede e não revoga dispositivo/permissão alheios (404).
		JsonNode taskA = grantOk(donoA.token(), deviceA.nodeId(), "TASK_EXECUTE", 120);
		JsonNode storageA = grantOk(donoA.token(), deviceA.nodeId(), "STORAGE_STORE", 120);
		mockMvc.perform(get("/network/browser-nodes/" + deviceA.nodeId() + "/permissions")
				.header("X-Session-Token", donoB.token()))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("BROWSER_NODE_UNKNOWN"));
		postGrant(donoB.token(), deviceA.nodeId(), Map.of("scope", "TASK_EXECUTE"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("BROWSER_NODE_UNKNOWN"));
		mockMvc
			.perform(post("/network/browser-nodes/" + deviceA.nodeId() + "/permissions/"
				+ taskA.get("id").asString() + "/revoke").header("X-Session-Token", donoB.token()))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("BROWSER_NODE_UNKNOWN"));

		// Credencial do dispositivo B não consome permissão do dispositivo A (404 sem vazar).
		JsonNode taskB = grantOk(donoB.token(), deviceB.nodeId(), "TASK_EXECUTE", 120);
		consume(deviceB.token(), consumeBody(taskA.get("id").asString(), "TASK_EXECUTE", 1L, "use-cruzado"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_UNKNOWN"));

		// Revogação explícita pelo dono: idempotente e bloqueia consumo.
		mockMvc.perform(post("/network/browser-nodes/" + deviceA.nodeId() + "/permissions/"
				+ taskA.get("id").asString() + "/revoke").header("X-Session-Token", donoA.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("REVOKED"))
			.andExpect(jsonPath("$.revokedReason").value("OWNER_REVOKED"));
		mockMvc.perform(post("/network/browser-nodes/" + deviceA.nodeId() + "/permissions/"
				+ taskA.get("id").asString() + "/revoke").header("X-Session-Token", donoA.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("REVOKED"));
		consume(deviceA.token(), consumeBody(taskA.get("id").asString(), "TASK_EXECUTE", 1L, "use-revogada"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_REVOKED"));
		assertThat(jdbc.queryForObject(
			"select count(*) from audit_logs where target_id = ? and action = 'BROWSER_PERMISSION_REVOKED' "
				+ "and metadata like '%OWNER_REVOKED%'",
			Integer.class, deviceA.nodeId())).isGreaterThanOrEqualTo(1);

		// Desligar consentimento de armazenamento derruba só STORAGE_STORE; TASK_EXECUTE segue vivo.
		JsonNode taskA2 = grantOk(donoA.token(), deviceA.nodeId(), "TASK_EXECUTE", 120);
		assertThat(taskA2.get("generation").asLong()).isEqualTo(2L);
		patchLimits(donoA.token(), deviceA.nodeId(), limits(256, 10, true, false)).andExpect(status().isOk());
		assertThat(permissionStatus(donoA.token(), deviceA.nodeId(), storageA.get("id").asString()))
			.isEqualTo("REVOKED");
		assertThat(permissionReason(storageA.get("id").asString())).isEqualTo("CONSENT_REVOKED");
		consume(deviceA.token(), consumeBody(storageA.get("id").asString(), "STORAGE_STORE", 1L, "use-storage-off"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_REVOKED"));
		consume(deviceA.token(), consumeBody(taskA2.get("id").asString(), "TASK_EXECUTE", 2L, "use-task-on"))
			.andExpect(status().isOk());

		// Desligar processamento derruba TASK_EXECUTE; religar permite conceder de novo com geração maior.
		JsonNode taskA3 = grantOk(donoA.token(), deviceA.nodeId(), "TASK_EXECUTE", 120);
		assertThat(taskA3.get("generation").asLong()).isEqualTo(3L);
		patchLimits(donoA.token(), deviceA.nodeId(), limits(256, 10, false, true)).andExpect(status().isOk());
		assertThat(permissionReason(taskA3.get("id").asString())).isEqualTo("CONSENT_REVOKED");
		consume(deviceA.token(), consumeBody(taskA3.get("id").asString(), "TASK_EXECUTE", 3L, "use-task-off"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("BROWSER_PERMISSION_REVOKED"));
		patchLimits(donoA.token(), deviceA.nodeId(), limits(256, 10, true, true)).andExpect(status().isOk());
		JsonNode storageA2 = grantOk(donoA.token(), deviceA.nodeId(), "STORAGE_STORE", 120);
		assertThat(storageA2.get("generation").asLong()).isEqualTo(2L);
		// Zerar a cota de armazenamento também revoga STORAGE_STORE.
		patchLimits(donoA.token(), deviceA.nodeId(), limits(0, 10, true, true)).andExpect(status().isOk());
		assertThat(permissionReason(storageA2.get("id").asString())).isEqualTo("CONSENT_REVOKED");

		// Revogar o dispositivo derruba tudo (permissões com NODE_REVOKED) e a credencial.
		JsonNode taskA4 = grantOk(donoA.token(), deviceA.nodeId(), "TASK_EXECUTE", 120);
		mockMvc.perform(post("/network/browser-nodes/" + deviceA.nodeId() + "/revoke")
				.header("X-Session-Token", donoA.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("REVOKED"));
		assertThat(permissionReason(taskA4.get("id").asString())).isEqualTo("NODE_REVOKED");
		consume(deviceA.token(), consumeBody(taskA4.get("id").asString(), "TASK_EXECUTE", 4L, "use-revogado"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("BROWSER_CREDENTIAL_INVALID"));
		postGrant(donoA.token(), deviceA.nodeId(), Map.of("scope", "TASK_EXECUTE"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_NODE_REVOKED"));
		mockMvc.perform(get("/network/browser-nodes/" + deviceA.nodeId() + "/permissions")
				.header("X-Session-Token", donoA.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == '" + taskB.get("id").asString() + "')]").isEmpty());
	}

	private ResultActions patchLimits(String sessionToken, String nodeId, Map<String, Object> limits)
			throws Exception {
		return mockMvc.perform(patch("/network/browser-nodes/" + nodeId).header("X-Session-Token", sessionToken)
			.contentType(MediaType.APPLICATION_JSON)
			.content(objectMapper.writeValueAsString(limits)));
	}

	private String permissionStatus(String sessionToken, String nodeId, String permissionId) throws Exception {
		MvcResult result = mockMvc.perform(get("/network/browser-nodes/" + nodeId + "/permissions")
				.header("X-Session-Token", sessionToken))
			.andExpect(status().isOk())
			.andReturn();
		JsonNode list = objectMapper.readTree(result.getResponse().getContentAsString());
		for (JsonNode item : list) {
			if (permissionId.equals(item.get("id").asString())) {
				return item.get("status").asString();
			}
		}
		throw new AssertionError("Permissao " + permissionId + " nao encontrada na listagem.");
	}

	private String permissionReason(String permissionId) {
		return jdbc.queryForObject("select revoked_reason from network_browser_permissions where id = ?",
			String.class, permissionId);
	}

	private static KeyPair newP256() throws Exception {
		KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
		generator.initialize(new ECGenParameterSpec("secp256r1"));
		return generator.generateKeyPair();
	}

	private static Map<String, Object> publicJwk(KeyPair pair) {
		ECPublicKey publicKey = (ECPublicKey) pair.getPublic();
		Map<String, Object> jwk = new LinkedHashMap<>();
		jwk.put("kty", "EC");
		jwk.put("crv", "P-256");
		jwk.put("x", coordinate(publicKey.getW().getAffineX()));
		jwk.put("y", coordinate(publicKey.getW().getAffineY()));
		return jwk;
	}

	private static String coordinate(BigInteger value) {
		byte[] raw = value.toByteArray();
		if (raw.length > 32 && raw[0] == 0) {
			raw = Arrays.copyOfRange(raw, raw.length - 32, raw.length);
		}
		byte[] fixed = new byte[32];
		System.arraycopy(raw, 0, fixed, 32 - raw.length, raw.length);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
	}

	private static String sign(KeyPair pair, String payload) throws Exception {
		Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
		signer.initSign(pair.getPrivate());
		signer.update(payload.getBytes(StandardCharsets.UTF_8));
		return Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
	}
}
