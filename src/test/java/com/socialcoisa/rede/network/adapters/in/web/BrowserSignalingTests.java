package com.socialcoisa.rede.network.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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
import org.springframework.test.web.servlet.ResultActions;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Etapa F da rede cooperativa: sinalização WebRTC e descoberta de pares entre nós BROWSER.
 *
 * <p>O que fica travado aqui: a lista de pares só devolve dispositivos ativos, com heartbeat
 * recente e WebRTC declarado (nunca o próprio chamador, nunca servidor); a chave pública sai sem
 * segredo; só há sinalização entre pares autorizados (suspenso, revogado, sem heartbeat, sem
 * WebRTC, servidor, desconhecido e a si mesmo são recusados); oferta, resposta e ICE entram na
 * caixa do destinatário e só ele confirma; sinal expirado não é entregue e é podado; a caixa tem
 * teto; e o payload é JSON de tamanho limitado. Todos os IDs de teste usam prefixo único para não
 * contaminar o banco H2 compartilhado.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class BrowserSignalingTests {

	private static final String PREFIX = "sig_" + UUID.randomUUID().toString().substring(0, 8) + "_";
	private static final String SESSION = "session_" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	private TestAuthHelper auth;
	private final List<String> nodeIds = new ArrayList<>();
	private final List<String> thumbprints = new ArrayList<>();

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
	}

	@AfterEach
	void tearDown() {
		for (String nodeId : nodeIds) {
			jdbc.update("delete from network_browser_signals where from_node_id = ? or to_node_id = ?",
				nodeId, nodeId);
			jdbc.update("delete from network_browser_permission_uses where node_id = ?", nodeId);
			jdbc.update("delete from network_browser_permissions where node_id = ?", nodeId);
			jdbc.update("delete from network_browser_credentials where node_id = ?", nodeId);
			jdbc.update("delete from network_nodes where id = ?", nodeId);
		}
		for (String thumbprint : thumbprints) {
			jdbc.update("delete from network_browser_challenges where key_thumbprint = ?", thumbprint);
		}
		jdbc.update("delete from network_nodes where id like ?", PREFIX + "%");
		jdbc.update("delete from network_browser_signals where id like ?", PREFIX + "%");
		nodeIds.clear();
		thumbprints.clear();
	}

	private record Device(String nodeId, String token, String thumbprint) {
	}

	private Device register(String sessionToken, String suffix, boolean webRtc, boolean heartbeat)
			throws Exception {
		KeyPair keys = newP256();
		JsonNode challenge = createChallenge(keys);
		Map<String, Object> limits = new LinkedHashMap<>();
		limits.put("storageMb", 64);
		limits.put("bandwidthMbps", 2);
		limits.put("processingEnabled", false);
		limits.put("storageEnabled", false);
		Map<String, Object> capabilities = new LinkedHashMap<>();
		capabilities.put("webCrypto", true);
		capabilities.put("indexedDb", true);
		capabilities.put("opfs", false);
		capabilities.put("webRtc", webRtc);
		capabilities.put("webWorker", true);
		capabilities.put("wasm", false);
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("displayName", "Navegador " + suffix);
		body.put("publicKey", publicJwk(keys));
		body.put("challengeId", challenge.get("challengeId").asString());
		body.put("signature", sign(keys, challenge.get("payload").asString()));
		body.put("runtimeVersion", "0.3.0-f");
		body.put("limits", limits);
		body.put("capabilities", capabilities);
		MvcResult result = mockMvc
			.perform(post("/network/browser-nodes").header("X-Session-Token", sessionToken)
				.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
			.andExpect(status().isOk())
			.andReturn();
		JsonNode registered = objectMapper.readTree(result.getResponse().getContentAsString());
		Device device = new Device(registered.get("nodeId").asString(),
			registered.get("credential").get("token").asString(),
			registered.get("keyThumbprint").asString());
		nodeIds.add(device.nodeId());
		thumbprints.add(device.thumbprint());
		if (heartbeat) {
			heartbeat(device.token());
		}
		return device;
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

	private void heartbeat(String bearer) throws Exception {
		mockMvc.perform(post("/network/browser-nodes/me/heartbeat")
				.header("Authorization", "Bearer " + bearer)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"runtimeVersion\":\"0.3.0-f\"}"))
			.andExpect(status().isOk());
	}

	private String session() throws Exception {
		return auth.authenticate("sig_owner_" + PREFIX + UUID.randomUUID().toString().substring(0, 4)).token();
	}

	private ResultActions send(String bearer, Map<String, Object> body) throws Exception {
		var request = post("/network/browser-nodes/me/signals").contentType(MediaType.APPLICATION_JSON);
		if (bearer != null) {
			request.header("Authorization", "Bearer " + bearer);
		}
		return mockMvc.perform(request.content(objectMapper.writeValueAsString(body)));
	}

	private static Map<String, Object> signal(String toNodeId, String sessionId, String kind, String payload) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("toNodeId", toNodeId);
		body.put("sessionId", sessionId);
		body.put("kind", kind);
		body.put("payload", payload);
		return body;
	}

	@Test
	void listaParesAtivos_comWebRtcSemProprioNemInativos() throws Exception {
		String owner = session();
		Device a = register(owner, "a", true, true);
		Device b = register(owner, "b", true, true);
		Device semWebRtc = register(owner, "semrtc", false, true);
		Device semHeartbeat = register(owner, "heartbeat0", true, false);
		Device suspenso = register(owner, "susp", true, true);
		jdbc.update("update network_nodes set status = 'SUSPENDED' where id = ?", suspenso.nodeId());
		String servidorId = PREFIX + "servidor";
		jdbc.update(
			"insert into network_nodes (id, display_name, owner_user_id, status, node_kind, "
			+ "profiles, declared_cpu_cores, declared_memory_mb, declared_disk_mb, "
			+ "declared_bandwidth_mbps, config_version, config_issued_at, created_at) "
			+ "values (?, ?, ?, 'ACTIVE', 'SERVER', '', 4, 8192, 50000, 1000, 1, ?, ?)",
			servidorId, "Servidor", "dono", Instant.now().toString(), Instant.now().toString());

		mockMvc.perform(get("/network/browser-nodes/me/peers").header("Authorization", "Bearer " + a.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.nodeId == '" + b.nodeId() + "')].publicKey.kty").value("EC"))
			.andExpect(jsonPath("$[?(@.nodeId == '" + b.nodeId() + "')].publicKey.crv").value("P-256"))
			.andExpect(jsonPath("$[?(@.nodeId == '" + b.nodeId() + "')].keyThumbprint").value(b.thumbprint()))
			.andExpect(jsonPath("$[?(@.nodeId == '" + b.nodeId() + "')].capabilities.webRtc").value(true))
			.andExpect(jsonPath("$[?(@.nodeId == '" + b.nodeId() + "')].publicKey.d").doesNotExist())
			.andExpect(jsonPath("$[*].nodeId").value(org.hamcrest.Matchers.not(
				org.hamcrest.Matchers.hasItems(a.nodeId(), semWebRtc.nodeId(), semHeartbeat.nodeId(),
					suspenso.nodeId(), servidorId))));

		// Nenhum dos não autorizados aparece: próprio, sem webRtc, sem heartbeat, suspenso, servidor.
		List<String> ids = List.of(a.nodeId(), semWebRtc.nodeId(), semHeartbeat.nodeId(), suspenso.nodeId(),
			servidorId);
		for (String id : ids) {
			mockMvc.perform(get("/network/browser-nodes/me/peers/" + id)
					.header("Authorization", "Bearer " + a.token()))
				.andExpect(status().is4xxClientError());
		}

		mockMvc.perform(get("/network/browser-nodes/me/peers/" + a.nodeId())
				.header("Authorization", "Bearer " + b.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.nodeId").value(a.nodeId()))
			.andExpect(jsonPath("$.keyThumbprint").value(a.thumbprint()));

		mockMvc.perform(get("/network/browser-nodes/me/peers").accept(MediaType.APPLICATION_JSON))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("BROWSER_CREDENTIAL_INVALID"));
	}

	@Test
	void sinalizaOfertaRespostaIceECadaUmSoVeSuaCaixa() throws Exception {
		String owner = session();
		Device a = register(owner, "a", true, true);
		Device b = register(owner, "b", true, true);
		Device c = register(owner, "c", true, true);

		MvcResult sent = send(a.token(), signal(b.nodeId(), SESSION, "OFFER", "{\"sdp\":\"v=0\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(org.hamcrest.Matchers.startsWith("nbs_")))
			.andExpect(jsonPath("$.fromNodeId").value(a.nodeId()))
			.andExpect(jsonPath("$.toNodeId").value(b.nodeId()))
			.andExpect(jsonPath("$.sessionId").value(SESSION))
			.andExpect(jsonPath("$.kind").value("OFFER"))
			.andExpect(jsonPath("$.payload").value("{\"sdp\":\"v=0\"}"))
			.andExpect(jsonPath("$.expiresAt").isNotEmpty())
			.andReturn();
		String signalId = objectMapper.readTree(sent.getResponse().getContentAsString()).get("id").asString();

		send(b.token(), signal(a.nodeId(), SESSION, "ANSWER", "{\"sdp\":\"v=0\"}")).andExpect(status().isOk());
		send(b.token(), signal(a.nodeId(), SESSION, "ICE", "{\"candidate\":\"candidate:1\"}"))
			.andExpect(status().isOk());

		// B recebe o sinal de A; A recebe os dois de B; C não recebe nada.
		mockMvc.perform(get("/network/browser-nodes/me/signals").header("Authorization", "Bearer " + b.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].id").value(signalId));
		mockMvc.perform(get("/network/browser-nodes/me/signals").header("Authorization", "Bearer " + a.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(2));
		mockMvc.perform(get("/network/browser-nodes/me/signals").header("Authorization", "Bearer " + c.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(0));

		// Filtro por sessão: outra sessão não devolve o sinal.
		mockMvc.perform(get("/network/browser-nodes/me/signals")
				.param("sessionId", "outra_sessao_000000000000")
				.header("Authorization", "Bearer " + b.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(0));

		// Só o destinatário confirma; quem não é destinatário recebe 404.
		mockMvc.perform(delete("/network/browser-nodes/me/signals/" + signalId)
				.header("Authorization", "Bearer " + c.token()))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("BROWSER_SIGNAL_UNKNOWN"));
		mockMvc.perform(delete("/network/browser-nodes/me/signals/" + signalId)
				.header("Authorization", "Bearer " + b.token()))
			.andExpect(status().isNoContent());
		mockMvc.perform(delete("/network/browser-nodes/me/signals/" + signalId)
				.header("Authorization", "Bearer " + b.token()))
			.andExpect(status().isNotFound());
		mockMvc.perform(get("/network/browser-nodes/me/signals").header("Authorization", "Bearer " + b.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(0));
	}

	@Test
	void parNaoAutorizado_eRecusadoComCodigoExplicito() throws Exception {
		String owner = session();
		Device a = register(owner, "a", true, true);
		Device b = register(owner, "b", true, true);
		Device semWebRtc = register(owner, "semrtc", false, true);
		Device semHeartbeat = register(owner, "heartbeat0", true, false);
		Device suspenso = register(owner, "susp", true, true);
		jdbc.update("update network_nodes set status = 'SUSPENDED' where id = ?", suspenso.nodeId());
		Device revogado = register(owner, "rev", true, true);
		jdbc.update("update network_nodes set status = 'REVOKED' where id = ?", revogado.nodeId());
		String servidorId = PREFIX + "servidor";
		jdbc.update(
			"insert into network_nodes (id, display_name, owner_user_id, status, node_kind, "
			+ "profiles, declared_cpu_cores, declared_memory_mb, declared_disk_mb, "
			+ "declared_bandwidth_mbps, config_version, config_issued_at, created_at) "
			+ "values (?, ?, ?, 'ACTIVE', 'SERVER', '', 4, 8192, 50000, 1000, 1, ?, ?)",
			servidorId, "Servidor", "dono", Instant.now().toString(), Instant.now().toString());

		send(a.token(), signal(suspenso.nodeId(), SESSION, "OFFER", "{\"sdp\":\"x\"}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("BROWSER_PEER_NOT_AUTHORIZED"));
		send(a.token(), signal(revogado.nodeId(), SESSION, "OFFER", "{\"sdp\":\"x\"}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("BROWSER_PEER_NOT_AUTHORIZED"));
		send(a.token(), signal(semHeartbeat.nodeId(), SESSION, "OFFER", "{\"sdp\":\"x\"}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("BROWSER_PEER_NOT_AUTHORIZED"));
		send(a.token(), signal(semWebRtc.nodeId(), SESSION, "OFFER", "{\"sdp\":\"x\"}"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("BROWSER_PEER_UNSUPPORTED"));
		send(a.token(), signal(servidorId, SESSION, "OFFER", "{\"sdp\":\"x\"}"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("BROWSER_PEER_UNKNOWN"));
		send(a.token(), signal(PREFIX + "nao_existe", SESSION, "OFFER", "{\"sdp\":\"x\"}"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("BROWSER_PEER_UNKNOWN"));
		send(a.token(), signal(a.nodeId(), SESSION, "OFFER", "{\"sdp\":\"x\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_SIGNAL_SELF"));

		// Credencial de quem foi suspenso não opera mais a caixa.
		send(suspenso.token(), signal(b.nodeId(), SESSION, "OFFER", "{\"sdp\":\"x\"}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("BROWSER_NODE_INACTIVE"));
		send(revogado.token(), signal(b.nodeId(), SESSION, "OFFER", "{\"sdp\":\"x\"}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("BROWSER_NODE_REVOKED"));
		send(null, signal(b.nodeId(), SESSION, "OFFER", "{\"sdp\":\"x\"}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("BROWSER_CREDENTIAL_INVALID"));
	}

	@Test
	void sinalInvalidoMoedaGrandeEDemais_eRecusado() throws Exception {
		String owner = session();
		Device a = register(owner, "a", true, true);
		Device b = register(owner, "b", true, true);

		send(a.token(), signal(b.nodeId(), SESSION, "TASK", "{\"sdp\":\"x\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_SIGNAL_INVALID"));
		send(a.token(), signal(b.nodeId(), "curta", "OFFER", "{\"sdp\":\"x\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_SIGNAL_INVALID"));
		send(a.token(), signal(b.nodeId(), SESSION, "OFFER", "nao e json"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_SIGNAL_INVALID"));
		send(a.token(), signal(b.nodeId(), SESSION, "OFFER", "[1,2,3]"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_SIGNAL_INVALID"));
		send(a.token(), signal(b.nodeId(), SESSION, "OFFER", "{\"sdp\":\"" + "a".repeat(33_000) + "\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_SIGNAL_INVALID"));
		mockMvc.perform(post("/network/browser-nodes/me/signals")
				.header("Authorization", "Bearer " + a.token())
				.contentType(MediaType.APPLICATION_JSON))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BROWSER_SIGNAL_INVALID"));
	}

	@Test
	void sinalExpiradoNaoEEntregueEPodadoOpotunisticamente() throws Exception {
		String owner = session();
		Device a = register(owner, "a", true, true);
		Device b = register(owner, "b", true, true);
		String expiredId = PREFIX + "expired";
		Instant past = Instant.now().minusSeconds(300);
		jdbc.update(
			"insert into network_browser_signals (id, from_node_id, to_node_id, session_id, signal_kind, "
			+ "payload, created_at, expires_at) values (?, ?, ?, ?, 'OFFER', '{\"sdp\":\"velho\"}', ?, ?)",
			expiredId, a.nodeId(), b.nodeId(), SESSION, Timestamp.from(past.minusSeconds(120)),
			Timestamp.from(past));

		mockMvc.perform(get("/network/browser-nodes/me/signals").header("Authorization", "Bearer " + b.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(0));

		// O envio seguinte faz a poda oportunista do vencido.
		send(a.token(), signal(b.nodeId(), SESSION, "ICE", "{\"candidate\":\"novo\"}"))
			.andExpect(status().isOk());
		Integer remaining = jdbc.queryForObject(
			"select count(*) from network_browser_signals where id = ?", Integer.class, expiredId);
		assertThat(remaining).isZero();
	}

	@Test
	void caixaCheiaRecusaCom429() throws Exception {
		String owner = session();
		Device a = register(owner, "a", true, true);
		Device b = register(owner, "b", true, true);
		Instant now = Instant.now();
		for (int i = 0; i < 100; i++) {
			jdbc.update(
				"insert into network_browser_signals (id, from_node_id, to_node_id, session_id, signal_kind, "
				+ "payload, created_at, expires_at) values (?, ?, ?, ?, 'ICE', '{\"candidate\":\"x\"}', ?, ?)",
				PREFIX + "fill" + i, a.nodeId(), b.nodeId(), SESSION, Timestamp.from(now),
				Timestamp.from(now.plusSeconds(120)));
		}
		send(a.token(), signal(b.nodeId(), SESSION, "OFFER", "{\"sdp\":\"x\"}"))
			.andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.code").value("BROWSER_SIGNAL_QUEUE_FULL"));
	}

	// --- P-256 helpers no mesmo formato do runtime (P1363 base64url) ---

	private static KeyPair newP256() throws Exception {
		KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
		generator.initialize(new ECGenParameterSpec("secp256r1"));
		return generator.generateKeyPair();
	}

	private static Map<String, Object> publicJwk(KeyPair pair) {
		ECPublicKey pub = (ECPublicKey) pair.getPublic();
		Map<String, Object> jwk = new LinkedHashMap<>();
		jwk.put("kty", "EC");
		jwk.put("crv", "P-256");
		jwk.put("x", coordinate(pub.getW().getAffineX()));
		jwk.put("y", coordinate(pub.getW().getAffineY()));
		return jwk;
	}

	private static String coordinate(BigInteger value) {
		byte[] raw = value.toByteArray();
		byte[] fixed = new byte[32];
		int copy = Math.min(raw.length, 32);
		System.arraycopy(raw, raw.length - copy, fixed, 32 - copy, copy);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
	}

	private static String sign(KeyPair pair, String payload) throws Exception {
		Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
		signer.initSign(pair.getPrivate());
		signer.update(payload.getBytes(StandardCharsets.UTF_8));
		return Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
	}
}
