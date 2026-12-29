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
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.network.application.port.out.NetworkNodeRepository;
import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.socialcoisa.rede.shared.web.TestDatabase;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Etapa B da rede cooperativa: identidade e contratos do nó BROWSER.
 *
 * <p>O que está travado aqui: registro em duas fases com desafio de uso único + assinatura P256,
 * credencial curta só como hash no banco, renovação por prova de posse sem sessão, replay e
 * expiração recusados, revogação bloqueando novas operações, isolamento entre donos e o nó BROWSER
 * fora do scheduler e da API key de servidor.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class BrowserNodesTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private NetworkNodeRepository nodeRepository;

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
		jdbc.update("delete from network_browser_credentials");
		jdbc.update("delete from network_browser_challenges");
		jdbc.update("delete from network_tasks");
		jdbc.update("delete from network_node_keys");
		jdbc.update("delete from network_provision_tokens");
		jdbc.update("delete from network_nodes");
	}

	@Test
	void registro_com_sessao_cria_no_browser_e_credencial_so_em_hash() throws Exception {
		var dono = auth.authenticate("browser_owner_1");
		KeyPair keys = newP256();
		JsonNode registered = register(dono.token(), keys, "Navegador do dono", limits(512, 20, true, true),
			Map.of("webCrypto", true, "opfs", false));

		String nodeId = registered.get("nodeId").asString();
		String token = registered.get("credential").get("token").asString();
		assertThat(nodeId).startsWith("nb_");
		assertThat(registered.get("status").asString()).isEqualTo("ACTIVE");
		assertThat(token).startsWith("bnc_");
		assertThat(registered.get("keyThumbprint").asString()).hasSize(43);
		assertThat(registered.get("limits").get("storageMb").asInt()).isEqualTo(512);
		assertThat(registered.get("limits").get("bandwidthMbps").asInt()).isEqualTo(20);
		assertThat(registered.get("limits").get("processingEnabled").asBoolean()).isTrue();
		assertThat(registered.get("limits").get("storageEnabled").asBoolean()).isTrue();
		assertThat(registered.get("capabilities").get("webCrypto").asBoolean()).isTrue();
		assertThat(registered.get("capabilities").get("opfs").asBoolean()).isFalse();

		Map<String, Object> row = jdbc.queryForMap(
			"select node_kind, status, profiles, browser_storage_mb, browser_bandwidth_mbps, "
				+ "browser_processing_enabled, browser_storage_enabled, device_key_thumbprint, browser_capabilities "
				+ "from network_nodes where id = ?", nodeId);
		assertThat(row.get("node_kind")).isEqualTo("BROWSER");
		assertThat(row.get("status")).isEqualTo("ACTIVE");
		assertThat(row.get("profiles")).isEqualTo("");
		assertThat(((Number) row.get("browser_storage_mb")).intValue()).isEqualTo(512);
		assertThat(((Number) row.get("browser_bandwidth_mbps")).intValue()).isEqualTo(20);
		assertThat(row.get("device_key_thumbprint")).isEqualTo(registered.get("keyThumbprint").asString());
		assertThat(row.get("browser_capabilities").toString()).contains("webCrypto");

		// A credencial em claro só existe na resposta: o banco guarda o hash SHA-256.
		Map<String, Object> cred = jdbc.queryForMap(
			"select credential_hash, credential_prefix, expires_at, revoked_at from network_browser_credentials "
				+ "where node_id = ?", nodeId);
		assertThat(cred.get("credential_hash").toString()).hasSize(64);
		assertThat(cred.get("credential_hash")).isNotEqualTo(token);
		assertThat(cred.get("revoked_at")).isNull();
		assertThat(cred.get("credential_prefix").toString()).startsWith("bnc_");
		Integer plainMatches = jdbc.queryForObject(
			"select count(*) from network_browser_credentials where credential_hash = ?", Integer.class, token);
		assertThat(plainMatches).isZero();
		Integer usedChallenges = jdbc.queryForObject(
			"select count(*) from network_browser_challenges where used_at is not null", Integer.class);
		assertThat(usedChallenges).isEqualTo(1);

		// Heartbeat pela credencial bearer atualiza o último contato e a versão do runtime.
		mockMvc.perform(post("/network/browser-nodes/me/heartbeat")
				.header("Authorization", "Bearer " + token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("runtimeVersion", "0.1.0"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.nodeId").value(nodeId))
			.andExpect(jsonPath("$.status").value("ACTIVE"))
			.andExpect(jsonPath("$.runtimeVersion").value("0.1.0"))
			.andExpect(jsonPath("$.limits.storageMb").value(512))
			.andExpect(jsonPath("$.capabilities.webCrypto").value(true));

		assertThat(jdbc.queryForObject("select runtime_version from network_nodes where id = ?", String.class,
			nodeId)).isEqualTo("0.1.0");
		assertThat(jdbc.queryForObject("select last_seen_at from network_nodes where id = ?", Timestamp.class,
			nodeId)).isNotNull();

		// Heartbeat sem credencial ou com credencial inventada é 401.
		mockMvc.perform(post("/network/browser-nodes/me/heartbeat")
				.contentType(MediaType.APPLICATION_JSON).content("{\"runtimeVersion\":\"0.1.0\"}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("BROWSER_CREDENTIAL_INVALID"));
		mockMvc.perform(post("/network/browser-nodes/me/heartbeat")
				.header("Authorization", "Bearer bnc_invalido")
				.contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isUnauthorized());

		// Listagem do dono mostra o dispositivo com o mesmo quadro.
		mockMvc.perform(get("/network/browser-nodes").header("X-Session-Token", dono.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].id").value(nodeId))
			.andExpect(jsonPath("$[0].limits.storageMb").value(512))
			.andExpect(jsonPath("$[0].credentialExpiresAt").isNotEmpty());
	}

	@Test
	void registro_sem_sessao_e_recusado_pelo_interceptor() throws Exception {
		KeyPair keys = newP256();
		JsonNode challenge = createChallenge("REGISTER", keys, null);
		Map<String, Object> body = registerBody(keys, challenge, "Sem sessao", limits(100, 10, false, false),
			Map.of());
		mockMvc.perform(post("/network/browser-nodes").contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(body)))
			.andExpect(status().isUnauthorized());
		// O desafio não foi consumido porque a escrita nem chegou ao controller.
		assertThat(jdbc.queryForObject("select count(*) from network_browser_challenges where used_at is not null",
			Integer.class)).isZero();
	}

	@Test
	void desafio_e_de_uso_unico_expira_e_recusa_assinatura_ou_proposito_errado() throws Exception {
		var dono = auth.authenticate("browser_owner_2");

		// Replay: o mesmo desafio não registra duas vezes.
		KeyPair key1 = newP256();
		JsonNode challenge1 = createChallenge("REGISTER", key1, null);
		String signature1 = sign(key1, challenge1.get("payload").asString());
		mockMvc.perform(post("/network/browser-nodes").header("X-Session-Token", dono.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(registerBodyWithSignature(key1, challenge1,
					signature1, "Replay", limits(100, 10, false, false), Map.of()))))
			.andExpect(status().isOk());
		mockMvc.perform(post("/network/browser-nodes").header("X-Session-Token", dono.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(registerBodyWithSignature(key1, challenge1,
					signature1, "Replay", limits(100, 10, false, false), Map.of()))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_CHALLENGE_REPLAY"));

		// Desafio expirado.
		KeyPair key2 = newP256();
		JsonNode challenge2 = createChallenge("REGISTER", key2, null);
		jdbc.update("update network_browser_challenges set expires_at = ? where id = ?",
			Timestamp.from(Instant.now().minusSeconds(60)), challenge2.get("challengeId").asString());
		mockMvc.perform(post("/network/browser-nodes").header("X-Session-Token", dono.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(registerBody(key2, challenge2, "Expirado",
					limits(100, 10, false, false), Map.of()))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_CHALLENGE_EXPIRED"));

		// Assinatura inválida não consome o desafio: assinar de novo com a chave certa funciona.
		KeyPair key3 = newP256();
		JsonNode challenge3 = createChallenge("REGISTER", key3, null);
		KeyPair other = newP256();
		mockMvc.perform(post("/network/browser-nodes").header("X-Session-Token", dono.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(registerBodyWithSignature(key3, challenge3,
					sign(other, challenge3.get("payload").asString()), "Assinatura errada",
					limits(100, 10, false, false), Map.of()))))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("BROWSER_PROOF_INVALID"));
		mockMvc.perform(post("/network/browser-nodes").header("X-Session-Token", dono.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(registerBody(key3, challenge3, "Assinado",
					limits(100, 10, false, false), Map.of()))))
			.andExpect(status().isOk());

		// Desafio de uma chave não registra outra chave.
		KeyPair keyA = newP256();
		KeyPair keyB = newP256();
		JsonNode challengeA = createChallenge("REGISTER", keyA, null);
		mockMvc.perform(post("/network/browser-nodes").header("X-Session-Token", dono.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(registerBody(keyB, challengeA, "Chave trocada",
					limits(100, 10, false, false), Map.of()))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_CHALLENGE_INVALID"));

		// Proposito diferente: desafio RENEW não serve para registro.
		KeyPair key4 = newP256();
		String nodeId = register(dono.token(), key4, "Renovavel", limits(100, 10, false, false), Map.of())
			.get("nodeId").asString();
		JsonNode renewChallenge = createChallenge("RENEW", key4, nodeId);
		mockMvc.perform(post("/network/browser-nodes").header("X-Session-Token", dono.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(registerBody(key4, renewChallenge, "Proposito trocado",
					limits(100, 10, false, false), Map.of()))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_CHALLENGE_INVALID"));
	}

	@Test
	void renovacao_usa_prova_de_posse_sem_sessao_e_rotaciona_a_credencial() throws Exception {
		var dono = auth.authenticate("browser_owner_3");
		KeyPair keys = newP256();
		JsonNode registered = register(dono.token(), keys, "Renovacao", limits(256, 15, true, false), Map.of());
		String nodeId = registered.get("nodeId").asString();
		String oldToken = registered.get("credential").get("token").asString();

		JsonNode challenge = createChallenge("RENEW", keys, nodeId);
		String signature = sign(keys, challenge.get("payload").asString());
		MvcResult renewed = mockMvc.perform(post("/network/browser-nodes/me/credential")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("nodeId", nodeId, "publicKey", publicJwk(keys),
					"challengeId", challenge.get("challengeId").asString(), "signature", signature))))
			.andExpect(status().isOk())
			.andReturn();
		String newToken = objectMapper.readTree(renewed.getResponse().getContentAsString()).get("token").asString();
		assertThat(newToken).startsWith("bnc_").isNotEqualTo(oldToken);

		// A credencial anterior foi revogada na mesma transação.
		mockMvc.perform(post("/network/browser-nodes/me/heartbeat")
				.header("Authorization", "Bearer " + oldToken).contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isUnauthorized());
		mockMvc.perform(post("/network/browser-nodes/me/heartbeat")
				.header("Authorization", "Bearer " + newToken).contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isOk());

		// O mesmo desafio de renovação não pode ser repetido.
		mockMvc.perform(post("/network/browser-nodes/me/credential").contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("nodeId", nodeId, "publicKey", publicJwk(keys),
					"challengeId", challenge.get("challengeId").asString(), "signature", signature))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_CHALLENGE_REPLAY"));

		// Chave de outro dispositivo não obtém desafio de renovação para este nó.
		KeyPair otherKey = newP256();
		mockMvc.perform(post("/network/browser-nodes/challenge").contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("purpose", "RENEW", "publicKey", publicJwk(otherKey),
					"nodeId", nodeId))))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("BROWSER_PROOF_INVALID"));

		// Nó desconhecido nem ganha desafio.
		mockMvc.perform(post("/network/browser-nodes/challenge").contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("purpose", "RENEW", "publicKey", publicJwk(keys),
					"nodeId", "nb_naoexiste"))))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("BROWSER_NODE_UNKNOWN"));

		// Credencial expirada para de autenticar; renovar com prova de posse volta a funcionar.
		jdbc.update("update network_browser_credentials set expires_at = ? where node_id = ?",
			Timestamp.from(Instant.now().minusSeconds(60)), nodeId);
		mockMvc.perform(post("/network/browser-nodes/me/heartbeat")
				.header("Authorization", "Bearer " + newToken).contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("BROWSER_CREDENTIAL_INVALID"));
		JsonNode freshChallenge = createChallenge("RENEW", keys, nodeId);
		MvcResult again = mockMvc.perform(post("/network/browser-nodes/me/credential")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("nodeId", nodeId, "publicKey", publicJwk(keys),
					"challengeId", freshChallenge.get("challengeId").asString(),
					"signature", sign(keys, freshChallenge.get("payload").asString())))))
			.andExpect(status().isOk())
			.andReturn();
		String rotated = objectMapper.readTree(again.getResponse().getContentAsString()).get("token").asString();
		mockMvc.perform(post("/network/browser-nodes/me/heartbeat")
				.header("Authorization", "Bearer " + rotated).contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isOk());
	}

	@Test
	void limites_capabilities_e_isolamento_entre_donos() throws Exception {
		var donoA = auth.authenticate("browser_owner_4a");
		var donoB = auth.authenticate("browser_owner_4b");
		KeyPair keyA = newP256();
		KeyPair keyB = newP256();
		JsonNode nodeA = register(donoA.token(), keyA, "Dispositivo A", limits(300, 30, false, true),
			Map.of("webCrypto", true, "indexedDb", true));
		JsonNode nodeB = register(donoB.token(), keyB, "Dispositivo B", limits(400, 40, true, false), Map.of());
		String idA = nodeA.get("nodeId").asString();
		String idB = nodeB.get("nodeId").asString();

		// Cada dono enxerga só o próprio dispositivo.
		mockMvc.perform(get("/network/browser-nodes").header("X-Session-Token", donoA.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].id").value(idA));
		mockMvc.perform(get("/network/browser-nodes").header("X-Session-Token", donoB.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].id").value(idB));

		// Dispositivo de outra conta é 404 em leitura, ajuste e revogação (não 403).
		mockMvc.perform(get("/network/browser-nodes/" + idA).header("X-Session-Token", donoB.token()))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("BROWSER_NODE_UNKNOWN"));
		mockMvc.perform(patch("/network/browser-nodes/" + idA).header("X-Session-Token", donoB.token())
				.contentType(MediaType.APPLICATION_JSON).content("{\"storageMb\":9999}"))
			.andExpect(status().isNotFound());
		mockMvc.perform(post("/network/browser-nodes/" + idA + "/revoke").header("X-Session-Token", donoB.token()))
			.andExpect(status().isNotFound());

		// Ajuste do dono reflete na lista e no heartbeat.
		mockMvc.perform(patch("/network/browser-nodes/" + idA).header("X-Session-Token", donoA.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("storageMb", 1024, "bandwidthMbps", 25,
					"processingEnabled", true, "storageEnabled", false))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.limits.storageMb").value(1024))
			.andExpect(jsonPath("$.limits.bandwidthMbps").value(25))
			.andExpect(jsonPath("$.limits.processingEnabled").value(true))
			.andExpect(jsonPath("$.limits.storageEnabled").value(false));
		mockMvc.perform(post("/network/browser-nodes/me/heartbeat")
				.header("Authorization", "Bearer " + nodeA.get("credential").get("token").asString())
				.contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.limits.storageMb").value(1024))
			.andExpect(jsonPath("$.limits.processingEnabled").value(true));

		// Limite ausente no registro, negativo, grande demais ou capability desconhecida: 400.
		KeyPair keyC = newP256();
		JsonNode challengeC = createChallenge("REGISTER", keyC, null);
		mockMvc.perform(post("/network/browser-nodes").header("X-Session-Token", donoA.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(registerBodyWithSignature(keyC, challengeC,
					sign(keyC, challengeC.get("payload").asString()), "Sem limites", null, Map.of()))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_LIMITS_INVALID"));
		mockMvc.perform(post("/network/browser-nodes").header("X-Session-Token", donoA.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(registerBody(keyC, challengeC, "Limite ruim",
					limits(-1, 10, false, false), Map.of()))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_LIMITS_INVALID"));
		mockMvc.perform(post("/network/browser-nodes").header("X-Session-Token", donoA.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(registerBody(keyC, challengeC, "Capability ruim",
					limits(10, 1, false, false), Map.of("telaMagica", true)))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_CAPABILITY_INVALID"));
		mockMvc.perform(patch("/network/browser-nodes/" + idA).header("X-Session-Token", donoA.token())
				.contentType(MediaType.APPLICATION_JSON).content("{\"storageMb\":-5}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_LIMITS_INVALID"));

		// Chave pública com componente privado é recusada.
		Map<String, Object> withPrivate = new LinkedHashMap<>(publicJwk(keyC));
		withPrivate.put("d", "nao-pode");
		mockMvc.perform(post("/network/browser-nodes/challenge").contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("purpose", "REGISTER", "publicKey", withPrivate))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_KEY_INVALID"));

		// A mesma chave não registra segundo dispositivo (clone/reuso).
		JsonNode cloneChallenge = createChallenge("REGISTER", keyA, null);
		mockMvc.perform(post("/network/browser-nodes").header("X-Session-Token", donoB.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(registerBody(keyA, cloneChallenge, "Clone",
					limits(10, 1, false, false), Map.of()))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_KEY_ALREADY_REGISTERED"));

		// Proposito invalido e desafio sem corpo.
		mockMvc.perform(post("/network/browser-nodes/challenge").contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("purpose", "OUTRO", "publicKey", publicJwk(keyC)))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_CHALLENGE_PURPOSE_INVALID"));
		mockMvc.perform(post("/network/browser-nodes/challenge").contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isBadRequest());
	}

	@Test
	void revogacao_derruba_credencial_e_impede_renovacao_e_novo_registro_da_chave() throws Exception {
		var dono = auth.authenticate("browser_owner_5");
		KeyPair keys = newP256();
		JsonNode registered = register(dono.token(), keys, "Revogavel", limits(128, 8, true, true), Map.of());
		String nodeId = registered.get("nodeId").asString();
		String token = registered.get("credential").get("token").asString();

		mockMvc.perform(post("/network/browser-nodes/" + nodeId + "/revoke")
				.header("X-Session-Token", dono.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("REVOKED"))
			.andExpect(jsonPath("$.credentialExpiresAt").doesNotExist());

		assertThat(jdbc.queryForObject("select status from network_nodes where id = ?", String.class, nodeId))
			.isEqualTo("REVOKED");
		assertThat(jdbc.queryForObject(
			"select count(*) from network_browser_credentials where node_id = ? and revoked_at is null",
			Integer.class, nodeId)).isZero();

		// Credencial revogada, renovação para nó revogado, ajuste de limites e re-registro da chave falham.
		mockMvc.perform(post("/network/browser-nodes/me/heartbeat")
				.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("BROWSER_CREDENTIAL_INVALID"));
		mockMvc.perform(post("/network/browser-nodes/challenge").contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("purpose", "RENEW", "publicKey", publicJwk(keys),
					"nodeId", nodeId))))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("BROWSER_NODE_REVOKED"));
		mockMvc.perform(patch("/network/browser-nodes/" + nodeId).header("X-Session-Token", dono.token())
				.contentType(MediaType.APPLICATION_JSON).content("{\"storageMb\":1}"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_NODE_REVOKED"));
		JsonNode newChallenge = createChallenge("REGISTER", keys, null);
		mockMvc.perform(post("/network/browser-nodes").header("X-Session-Token", dono.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(registerBody(keys, newChallenge, "Reuso",
					limits(10, 1, false, false), Map.of()))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_KEY_ALREADY_REGISTERED"));

		// Revogar de novo é idempotente: o estado terminal não muda.
		mockMvc.perform(post("/network/browser-nodes/" + nodeId + "/revoke")
				.header("X-Session-Token", dono.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("REVOKED"));
	}

	@Test
	void no_browser_fica_fora_do_scheduler_da_interface_de_servidor_e_da_api_key() throws Exception {
		var dono = auth.authenticate("browser_owner_6");
		KeyPair keys = newP256();
		JsonNode registered = register(dono.token(), keys, "Fora do scheduler", limits(64, 4, true, true),
			Map.of());
		String nodeId = registered.get("nodeId").asString();
		mockMvc.perform(post("/network/browser-nodes/me/heartbeat")
				.header("Authorization", "Bearer " + registered.get("credential").get("token").asString())
				.contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isOk());

		assertThat(nodeRepository.findCandidates(Instant.now().minusSeconds(3600), 100))
			.noneMatch(node -> node.id().equals(nodeId));
		assertThat(nodeRepository.list(100)).noneMatch(node -> node.id().equals(nodeId));
		var browser = nodeRepository.findById(nodeId).orElseThrow();
		assertThat(browser.isBrowser()).isTrue();
		assertThat(browser.canOperate()).isFalse();

		// A interface de servidor do participante não lista nem aceita operar o dispositivo.
		mockMvc.perform(get("/network/participant/nodes").header("X-Session-Token", dono.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(0));
		mockMvc.perform(get("/network/participant/nodes/" + nodeId)
				.header("X-Session-Token", dono.token()))
			.andExpect(status().isNotFound());
		mockMvc.perform(post("/network/participant/nodes/" + nodeId + "/pause")
				.header("X-Session-Token", dono.token()))
			.andExpect(status().isNotFound());

		// Admin não transforma BROWSER em nó de servidor emitindo API key.
		String admin = adminToken();
		mockMvc.perform(post("/admin/network/nodes/" + nodeId + "/keys").header("X-Session-Token", admin))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("NODE_KIND_UNSUPPORTED"));
		MvcResult list = mockMvc.perform(get("/admin/network/nodes").header("X-Session-Token", admin))
			.andExpect(status().isOk())
			.andReturn();
		assertThat(list.getResponse().getContentAsString()).doesNotContain(nodeId);
	}

	private String adminToken() throws Exception {
		var session = auth.authenticate("browser_admin");
		TestDatabase.setAdmin(session.userId());
		return session.token();
	}

	private JsonNode register(String sessionToken, KeyPair keys, String displayName, Map<String, Object> limits,
			Map<String, Boolean> capabilities) throws Exception {
		JsonNode challenge = createChallenge("REGISTER", keys, null);
		MvcResult result = mockMvc
			.perform(post("/network/browser-nodes").header("X-Session-Token", sessionToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(registerBody(keys, challenge, displayName, limits,
					capabilities))))
			.andExpect(status().isOk())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString());
	}

	private JsonNode createChallenge(String purpose, KeyPair keys, String nodeId) throws Exception {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("purpose", purpose);
		body.put("publicKey", publicJwk(keys));
		if (nodeId != null) {
			body.put("nodeId", nodeId);
		}
		MvcResult result = mockMvc
			.perform(post("/network/browser-nodes/challenge").contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(body)))
			.andExpect(status().isOk())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString());
	}

	private Map<String, Object> registerBody(KeyPair keys, JsonNode challenge, String displayName,
			Map<String, Object> limits, Map<String, Boolean> capabilities) throws Exception {
		return registerBodyWithSignature(keys, challenge, sign(keys, challenge.get("payload").asString()),
			displayName, limits, capabilities);
	}

	private Map<String, Object> registerBodyWithSignature(KeyPair keys, JsonNode challenge, String signature,
			String displayName, Map<String, Object> limits, Map<String, Boolean> capabilities) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("displayName", displayName);
		body.put("publicKey", publicJwk(keys));
		body.put("challengeId", challenge.get("challengeId").asString());
		body.put("signature", signature);
		body.put("runtimeVersion", "0.1.0");
		if (limits != null) {
			body.put("limits", limits);
		}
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
