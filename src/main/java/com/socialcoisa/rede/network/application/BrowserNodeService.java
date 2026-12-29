package com.socialcoisa.rede.network.application;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.network.application.port.out.BrowserNodeAuthRepository;
import com.socialcoisa.rede.network.application.port.out.BrowserNodeRepository;
import com.socialcoisa.rede.network.application.port.out.BrowserPermissionRepository;
import com.socialcoisa.rede.network.domain.BrowserChallengePurpose;
import com.socialcoisa.rede.network.domain.BrowserDeviceKey;
import com.socialcoisa.rede.network.domain.BrowserNodeLimits;
import com.socialcoisa.rede.network.domain.BrowserNodeRecord;
import com.socialcoisa.rede.network.domain.BrowserPermissionScope;
import com.socialcoisa.rede.network.domain.NodeStatus;
import com.socialcoisa.rede.shared.audit.AuditTrail;
import com.socialcoisa.rede.shared.security.Hashes;
import com.socialcoisa.rede.shared.web.ApiException;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Identidade de um nó {@code BROWSER}: o navegador gera uma chave ECDSA P-256 não exportável, o
 * Control Plane emite um desafio de uso único e só registra o dispositivo depois da assinatura. A
 * operação seguinte usa uma credencial bearer curta, renovável apenas com nova prova de posse.
 *
 * <p>Isto é o Control Plane de identidade, não o runtime do navegador. Nada aqui executa trabalho
 * nem concede permissão de tarefa: o nó nasce com {@code nodeKind = BROWSER} e perfis vazios, e o
 * scheduler nunca o escolhe. O que ele recebe é o direito de dizer "sou este dispositivo" e de
 * bater coração; os limites que o dono declarou ficam guardados para quando as etapas de
 * processamento e armazenamento cooperativos existirem.</p>
 */
@Service
public class BrowserNodeService {

	/** Prefixo reconhecível da credencial de navegador; nunca é segredo por si só. */
	static final String CREDENTIAL_PREFIX = "bnc_";

	/** Desafio assinado vive pouco: é prova de posse agora, não autorização guardada. */
	static final Duration CHALLENGE_TTL = Duration.ofMinutes(2);

	/** Credencial bearer curta: renovar exige assinar novo desafio com a chave do dispositivo. */
	static final Duration CREDENTIAL_TTL = Duration.ofMinutes(15);

	static final int MAX_STORAGE_MB = 1_048_576;
	static final int MAX_BANDWIDTH_MBPS = 10_000;
	private static final int MAX_LIST = 200;
	private static final int CREDENTIAL_SECRET_BYTES = 32;
	private static final int NONCE_BYTES = 24;
	private static final int PREFIX_LENGTH = 16;
	private static final int NODE_ID_SLICE = 6;
	private static final int MAX_RUNTIME_VERSION = 32;

	/** O que o navegador pode declarar suportar. É capability, nunca permissão. */
	private static final Set<String> KNOWN_CAPABILITIES = Set.of("webCrypto", "indexedDb", "opfs", "webRtc",
		"webWorker", "wasm");

	private final SecureRandom random = new SecureRandom();

	private final BrowserNodeRepository browserNodes;
	private final BrowserNodeAuthRepository auth;
	private final BrowserPermissionRepository permissions;
	private final AuditTrail audit;
	private final Clock clock;
	private final ObjectMapper objectMapper;

	BrowserNodeService(BrowserNodeRepository browserNodes, BrowserNodeAuthRepository auth,
			BrowserPermissionRepository permissions, AuditTrail audit, Clock clock, ObjectMapper objectMapper) {
		this.browserNodes = browserNodes;
		this.auth = auth;
		this.permissions = permissions;
		this.audit = audit;
		this.clock = clock;
		this.objectMapper = objectMapper;
	}

	/**
	 * Payload canônico assinado pelo dispositivo. Todos os campos que amarram o desafio entram
	 * aqui: trocar propósito, nó, chave ou validade invalida a assinatura. O mesmo formato é
	 * reproduzido no runtime do navegador.
	 */
	public static String canonicalChallengePayload(String purpose, String challengeId, String nonce,
			String keyThumbprint, String nodeId, String expiresAt) {
		return "enois-browser-node:v1\n"
			+ "purpose=" + purpose + "\n"
			+ "challengeId=" + challengeId + "\n"
			+ "nonce=" + nonce + "\n"
			+ "keyThumbprint=" + keyThumbprint + "\n"
			+ "nodeId=" + (nodeId == null ? "" : nodeId) + "\n"
			+ "expiresAt=" + expiresAt;
	}

	/**
	 * Emite desafio para registrar um dispositivo novo ({@code REGISTER}) ou renovar credencial de um
	 * nó existente ({@code RENEW}). Para renovar, o nó precisa existir, estar ativo e a chave
	 * apresentada tem de ser a mesma registrada — o desafio não é emitido para chave estranha.
	 */
	@Transactional
	public ChallengeIssued createChallenge(String purposeRaw, Map<String, Object> publicKey, String nodeIdRaw) {
		BrowserChallengePurpose purpose = parsePurpose(purposeRaw);
		BrowserDeviceKey key = parseKey(publicKey);
		String nodeId = trimToNull(nodeIdRaw);
		if (purpose == BrowserChallengePurpose.REGISTER) {
			if (nodeId != null) {
				throw new ApiException(400, "BROWSER_CHALLENGE_INVALID",
					"Desafio de registro nao aceita nodeId.");
			}
		}
		else {
			if (nodeId == null) {
				throw new ApiException(400, "BROWSER_NODE_ID_REQUIRED", "nodeId obrigatorio para renovar.");
			}
			BrowserNodeRecord node = browserNodes.findByNodeId(nodeId)
				.orElseThrow(() -> new ApiException(404, "BROWSER_NODE_UNKNOWN", "Dispositivo nao encontrado."));
			if (node.status() == NodeStatus.REVOKED) {
				throw new ApiException(403, "BROWSER_NODE_REVOKED", "Dispositivo revogado.");
			}
			if (node.status() != NodeStatus.ACTIVE) {
				throw new ApiException(403, "BROWSER_NODE_INACTIVE", "Dispositivo nao esta ativo.");
			}
			if (!node.keyThumbprint().equals(key.thumbprint())) {
				throw new ApiException(401, "BROWSER_PROOF_INVALID", "Chave nao corresponde ao dispositivo.");
			}
		}
		Instant now = now();
		Instant expiresAt = now.plus(CHALLENGE_TTL);
		String id = NodeIds.next("nbc");
		String nonce = randomSecret(NONCE_BYTES);
		String boundNodeId = purpose == BrowserChallengePurpose.RENEW ? nodeId : null;
		String payload = canonicalChallengePayload(purpose.name(), id, nonce, key.thumbprint(), boundNodeId,
			expiresAt.toString());
		auth.insertChallenge(new BrowserNodeAuthRepository.ChallengeRecord(id, nonce, purpose.name(), boundNodeId,
			key.thumbprint(), expiresAt, null, now));
		return new ChallengeIssued(id, purpose.name(), nonce, boundNodeId, key.thumbprint(), expiresAt.toString(),
			payload);
	}

	/**
	 * Registra o navegador como nó {@code BROWSER} vinculado à conta da sessão e devolve a primeira
	 * credencial curta. O nó nasce {@code ACTIVE} porque a ativação é um ato explícito do dono na
	 * própria conta somado à prova de posse; mesmo assim não pode operar tarefa de servidor — a
	 * política de {@code BROWSER} é outra e ainda será ligada nas etapas seguintes.
	 */
	@Transactional
	public Registration register(String ownerUserId, RegisterCommand command) {
		if (ownerUserId == null || ownerUserId.isBlank()) {
			throw new ApiException(401, "SESSION_REQUIRED", "Sessao obrigatoria para registrar dispositivo.");
		}
		if (command == null) {
			throw new ApiException(400, "BROWSER_REGISTRATION_INVALID", "Corpo do registro ausente.");
		}
		String displayName = sanitizeDisplayName(command.displayName());
		BrowserDeviceKey key = parseKey(command.publicKey());
		BrowserNodeLimits limits = requireLimits(command.limits());
		Map<String, Boolean> capabilities = sanitizeCapabilities(command.capabilities());
		String runtimeVersion = sanitizeRuntimeVersion(command.runtimeVersion());
		BrowserNodeAuthRepository.ChallengeRecord challenge = requireUsableChallenge(command.challengeId(),
			BrowserChallengePurpose.REGISTER, key, null);
		verifyProof(challenge, key, command.signature());
		if (browserNodes.findByThumbprint(key.thumbprint()).isPresent()) {
			throw new ApiException(409, "BROWSER_KEY_ALREADY_REGISTERED",
				"Chave do dispositivo ja registrada; gere uma chave nova ou renove o dispositivo existente.");
		}
		consumeChallenge(challenge.id());
		Instant now = now();
		String nodeId = NodeIds.next("nb");
		BrowserNodeRecord record = new BrowserNodeRecord(nodeId, ownerUserId, displayName, NodeStatus.ACTIVE,
			key.x(), key.y(), key.thumbprint(), limits.storageMb(), limits.bandwidthMbps(),
			limits.processingEnabled(), limits.storageEnabled(), capabilitiesJson(capabilities), runtimeVersion,
			null, now);
		try {
			browserNodes.create(record, now);
		}
		catch (DataIntegrityViolationException duplicate) {
			throw new ApiException(409, "BROWSER_KEY_ALREADY_REGISTERED",
				"Chave do dispositivo ja registrada.");
		}
		IssuedCredential credential = issueCredential(nodeId, ownerUserId, now);
		audit.record(ownerUserId, "BROWSER_NODE_REGISTERED", nodeId,
			"{\"keyThumbprint\":\"" + key.thumbprint() + "\",\"processingEnabled\":"
				+ limits.processingEnabled() + ",\"storageEnabled\":" + limits.storageEnabled() + "}");
		return new Registration(nodeId, NodeStatus.ACTIVE.name(), key.thumbprint(), key.publicJwk(), credential,
			limits, capabilities, now.toString());
	}

	/**
	 * Renova a credencial curta do dispositivo. A porta é pública de propósito (o runtime do
	 * navegador pode estar sem sessão restaurada), mas a autorização é a assinatura da chave do
	 * dispositivo sobre um desafio novo. A credencial anterior é revogada na mesma transação.
	 */
	@Transactional
	public IssuedCredential renew(String nodeIdRaw, Map<String, Object> publicKey, String challengeId,
			String signature) {
		String nodeId = trimToNull(nodeIdRaw);
		if (nodeId == null) {
			throw new ApiException(400, "BROWSER_NODE_ID_REQUIRED", "nodeId obrigatorio.");
		}
		BrowserDeviceKey key = parseKey(publicKey);
		BrowserNodeRecord node = browserNodes.findByNodeId(nodeId)
			.orElseThrow(() -> new ApiException(404, "BROWSER_NODE_UNKNOWN", "Dispositivo nao encontrado."));
		if (node.status() == NodeStatus.REVOKED) {
			throw new ApiException(403, "BROWSER_NODE_REVOKED", "Dispositivo revogado.");
		}
		if (node.status() != NodeStatus.ACTIVE) {
			throw new ApiException(403, "BROWSER_NODE_INACTIVE", "Dispositivo nao esta ativo.");
		}
		if (!node.keyThumbprint().equals(key.thumbprint())) {
			throw new ApiException(401, "BROWSER_PROOF_INVALID", "Chave nao corresponde ao dispositivo.");
		}
		BrowserNodeAuthRepository.ChallengeRecord challenge = requireUsableChallenge(challengeId,
			BrowserChallengePurpose.RENEW, key, nodeId);
		verifyProof(challenge, key, signature);
		consumeChallenge(challenge.id());
		IssuedCredential credential = issueCredential(nodeId, nodeId, now());
		audit.record(nodeId, "BROWSER_CREDENTIAL_RENEWED", nodeId, "{\"prefix\":\"" + credential.prefix() + "\"}");
		return credential;
	}

	/**
	 * Autentica a credencial bearer do navegador e registra o heartbeat. Devolve o dispositivo
	 * atualizado. Qualquer credencial inválida, revogada ou expirada é 401 sem distinguir o motivo;
	 * dispositivo revogado/inativo é 403, porque a identidade foi provada mas a operação não vale.
	 */
	@Transactional
	public BrowserNodeRecord heartbeat(String credentialToken, String runtimeVersion) {
		Instant now = clock.instant();
		AuthenticatedCredential authenticated = authenticateCredential(credentialToken, now);
		BrowserNodeRecord node = authenticated.node();
		String version = sanitizeRuntimeVersion(runtimeVersion);
		if (version == null) {
			version = node.runtimeVersion();
		}
		auth.touchLastUsed(authenticated.credential().id(), now);
		browserNodes.touchHeartbeat(node.nodeId(), version, now);
		return browserNodes.findByNodeId(node.nodeId()).orElse(node);
	}

	/**
	 * Autentica a credencial bearer curta e devolve o nó ativo, sem tocar heartbeat. Usado pelas
	 * rotas públicas de permissão do dispositivo (listar e consumir), que falam em nome do nó sem
	 * sessão de navegador.
	 */
	public BrowserNodeRecord requireCredentialNode(String credentialToken) {
		return authenticateCredential(credentialToken, clock.instant()).node();
	}

	private AuthenticatedCredential authenticateCredential(String credentialToken, Instant now) {
		String token = trimToNull(credentialToken);
		if (token == null) {
			throw new ApiException(401, "BROWSER_CREDENTIAL_INVALID", "Credencial de navegador ausente.");
		}
		BrowserNodeAuthRepository.CredentialRecord credential = auth.findCredentialByHash(Hashes.sha256Hex(token))
			.orElseThrow(() -> new ApiException(401, "BROWSER_CREDENTIAL_INVALID",
				"Credencial de navegador invalida ou expirada."));
		if (!credential.active(now)) {
			throw new ApiException(401, "BROWSER_CREDENTIAL_INVALID",
				"Credencial de navegador invalida ou expirada.");
		}
		BrowserNodeRecord node = browserNodes.findByNodeId(credential.nodeId())
			.orElseThrow(() -> new ApiException(401, "BROWSER_CREDENTIAL_INVALID",
				"Credencial de navegador invalida ou expirada."));
		if (node.status() == NodeStatus.REVOKED) {
			throw new ApiException(403, "BROWSER_NODE_REVOKED", "Dispositivo revogado.");
		}
		if (node.status() != NodeStatus.ACTIVE) {
			throw new ApiException(403, "BROWSER_NODE_INACTIVE", "Dispositivo nao esta ativo.");
		}
		return new AuthenticatedCredential(node, credential);
	}

	@Transactional(readOnly = true)
	public List<OwnedBrowserNode> listOwned(String ownerUserId) {
		Instant now = clock.instant();
		return browserNodes.listByOwner(ownerUserId, MAX_LIST).stream()
			.map(node -> new OwnedBrowserNode(node, activeCredentialExpiry(node.nodeId(), now)))
			.toList();
	}

	@Transactional(readOnly = true)
	public OwnedBrowserNode getOwned(String ownerUserId, String nodeId) {
		BrowserNodeRecord node = requireOwned(ownerUserId, nodeId);
		return new OwnedBrowserNode(node, activeCredentialExpiry(node.nodeId(), clock.instant()));
	}

	/** Ajusta os limites e consentimentos do próprio dispositivo; campo ausente mantém o atual. */
	@Transactional
	public OwnedBrowserNode updateLimits(String ownerUserId, String nodeId, Integer storageMb,
			Integer bandwidthMbps, Boolean processingEnabled, Boolean storageEnabled) {
		BrowserNodeRecord node = requireOwned(ownerUserId, nodeId);
		if (node.status() == NodeStatus.REVOKED) {
			throw new ApiException(409, "BROWSER_NODE_REVOKED", "Dispositivo revogado nao muda.");
		}
		int nextStorage = storageMb == null ? node.storageMb() : validateStorage(storageMb);
		int nextBandwidth = bandwidthMbps == null ? node.bandwidthMbps() : validateBandwidth(bandwidthMbps);
		boolean nextProcessing = processingEnabled == null ? node.processingEnabled() : processingEnabled;
		boolean nextStorageEnabled = storageEnabled == null ? node.storageEnabled() : storageEnabled;
		Instant now = now();
		browserNodes.updateLimits(nodeId, nextStorage, nextBandwidth, nextProcessing, nextStorageEnabled, now);
		// Retirar o consentimento derruba na mesma transação as permissões do escopo correspondente:
		// o dispositivo não pode continuar com um lease antigo para algo que o dono desligou.
		int revokedPermissions = 0;
		if (!nextProcessing) {
			revokedPermissions += permissions.revokeAllByScope(nodeId, BrowserPermissionScope.TASK_EXECUTE.name(),
				ownerUserId, "CONSENT_REVOKED", now);
		}
		if (!nextStorageEnabled || nextStorage <= 0) {
			revokedPermissions += permissions.revokeAllByScope(nodeId, BrowserPermissionScope.STORAGE_STORE.name(),
				ownerUserId, "CONSENT_REVOKED", now);
		}
		if (revokedPermissions > 0) {
			audit.record(ownerUserId, "BROWSER_PERMISSION_REVOKED", nodeId,
				"{\"reason\":\"CONSENT_REVOKED\",\"count\":" + revokedPermissions + "}");
		}
		audit.record(ownerUserId, "BROWSER_NODE_LIMITS_UPDATED", nodeId,
			"{\"storageMb\":" + nextStorage + ",\"bandwidthMbps\":" + nextBandwidth
				+ ",\"processingEnabled\":" + nextProcessing + ",\"storageEnabled\":" + nextStorageEnabled + "}");
		return getOwned(ownerUserId, nodeId);
	}

	/** Revoga o dispositivo: status terminal e credenciais curtas derrubadas na mesma transação. */
	@Transactional
	public OwnedBrowserNode revoke(String ownerUserId, String nodeId) {
		BrowserNodeRecord node = requireOwned(ownerUserId, nodeId);
		Instant now = clock.instant();
		boolean alreadyRevoked = node.status() == NodeStatus.REVOKED;
		if (!alreadyRevoked) {
			browserNodes.revoke(nodeId, ownerUserId, now);
		}
		int revoked = auth.revokeActiveByNode(nodeId, ownerUserId, now);
		int revokedPermissions = permissions.revokeAllByNode(nodeId, ownerUserId, "NODE_REVOKED", now);
		if (!alreadyRevoked) {
			audit.record(ownerUserId, "BROWSER_NODE_REVOKED", nodeId,
				"{\"credentialsRevoked\":" + revoked + ",\"permissionsRevoked\":" + revokedPermissions + "}");
		}
		return getOwned(ownerUserId, nodeId);
	}

	public Map<String, Boolean> capabilitiesOf(BrowserNodeRecord node) {
		if (node.capabilitiesJson() == null || node.capabilitiesJson().isBlank()) {
			return Map.of();
		}
		try {
			Map<String, Boolean> parsed = objectMapper.readValue(node.capabilitiesJson(),
				new TypeReference<LinkedHashMap<String, Boolean>>() {
				});
			return parsed == null ? Map.of() : Map.copyOf(parsed);
		}
		catch (RuntimeException invalid) {
			return Map.of();
		}
	}

	private IssuedCredential issueCredential(String nodeId, String actorId, Instant now) {
		auth.revokeActiveByNode(nodeId, actorId, now);
		String secret = randomSecret(CREDENTIAL_SECRET_BYTES);
		String head = CREDENTIAL_PREFIX + shortId(nodeId) + "_";
		String token = head + secret;
		String prefix = head.length() <= PREFIX_LENGTH ? head : head.substring(0, PREFIX_LENGTH);
		String credentialId = NodeIds.next("bc");
		Instant expiresAt = now.plus(CREDENTIAL_TTL);
		auth.insertCredential(new BrowserNodeAuthRepository.CredentialRecord(credentialId, nodeId,
			Hashes.sha256Hex(token), prefix, now, expiresAt, null, null));
		return new IssuedCredential(token, prefix, expiresAt.toString());
	}

	private BrowserNodeAuthRepository.ChallengeRecord requireUsableChallenge(String challengeIdRaw,
			BrowserChallengePurpose expectedPurpose, BrowserDeviceKey key, String expectedNodeId) {
		String challengeId = trimToNull(challengeIdRaw);
		if (challengeId == null) {
			throw new ApiException(400, "BROWSER_CHALLENGE_REQUIRED", "Desafio obrigatorio.");
		}
		BrowserNodeAuthRepository.ChallengeRecord challenge = auth.findChallenge(challengeId)
			.orElseThrow(() -> new ApiException(404, "BROWSER_CHALLENGE_UNKNOWN", "Desafio desconhecido."));
		if (challenge.used()) {
			throw new ApiException(409, "BROWSER_CHALLENGE_REPLAY", "Desafio ja utilizado.");
		}
		if (!expectedPurpose.name().equals(challenge.purpose())
				|| !challenge.keyThumbprint().equals(key.thumbprint())
				|| !Objects.equals(trimToNull(challenge.nodeId()), trimToNull(expectedNodeId))) {
			throw new ApiException(409, "BROWSER_CHALLENGE_INVALID", "Desafio nao corresponde a esta operacao.");
		}
		if (challenge.expired(clock.instant())) {
			throw new ApiException(409, "BROWSER_CHALLENGE_EXPIRED", "Desafio expirado; peca outro.");
		}
		return challenge;
	}

	private void verifyProof(BrowserNodeAuthRepository.ChallengeRecord challenge, BrowserDeviceKey key,
			String signature) {
		String expiresAt = challenge.expiresAt().truncatedTo(ChronoUnit.MILLIS).toString();
		String payload = canonicalChallengePayload(challenge.purpose(), challenge.id(), challenge.nonce(),
			challenge.keyThumbprint(), challenge.nodeId(), expiresAt);
		if (!key.verify(payload, signature)) {
			throw new ApiException(401, "BROWSER_PROOF_INVALID", "Assinatura do dispositivo invalida.");
		}
	}

	private void consumeChallenge(String challengeId) {
		if (auth.markChallengeUsed(challengeId, clock.instant()) == 0) {
			throw new ApiException(409, "BROWSER_CHALLENGE_REPLAY", "Desafio ja utilizado ou expirado.");
		}
	}

	private BrowserNodeRecord requireOwned(String ownerUserId, String nodeId) {
		BrowserNodeRecord node = browserNodes.findByNodeId(nodeId)
			.orElseThrow(() -> new ApiException(404, "BROWSER_NODE_UNKNOWN", "Dispositivo nao encontrado."));
		if (!node.ownerUserId().equals(ownerUserId)) {
			// Dispositivo de outra conta é 404, não 403: 403 confirmaria que o id existe.
			throw new ApiException(404, "BROWSER_NODE_UNKNOWN", "Dispositivo nao encontrado.");
		}
		return node;
	}

	private Instant activeCredentialExpiry(String nodeId, Instant now) {
		return auth.findActiveByNode(nodeId, now).map(BrowserNodeAuthRepository.CredentialRecord::expiresAt)
			.orElse(null);
	}

	private static BrowserChallengePurpose parsePurpose(String raw) {
		String value = trimToNull(raw);
		if (value == null) {
			throw new ApiException(400, "BROWSER_CHALLENGE_PURPOSE_INVALID", "Proposito do desafio ausente.");
		}
		try {
			return BrowserChallengePurpose.valueOf(value);
		}
		catch (IllegalArgumentException invalid) {
			throw new ApiException(400, "BROWSER_CHALLENGE_PURPOSE_INVALID", "Proposito de desafio invalido.");
		}
	}

	private static BrowserDeviceKey parseKey(Map<String, Object> publicKey) {
		if (publicKey == null) {
			throw new ApiException(400, "BROWSER_KEY_INVALID", "Chave publica do dispositivo ausente.");
		}
		try {
			return BrowserDeviceKey.fromJwk(publicKey);
		}
		catch (IllegalArgumentException invalid) {
			throw new ApiException(400, "BROWSER_KEY_INVALID",
				invalid.getMessage() == null ? "Chave publica do dispositivo invalida." : invalid.getMessage());
		}
	}

	private static String sanitizeDisplayName(String raw) {
		String value = trimToNull(raw);
		if (value == null) {
			throw new ApiException(400, "BROWSER_DISPLAY_NAME_INVALID", "Nome do dispositivo obrigatorio.");
		}
		if (value.length() > 120) {
			throw new ApiException(400, "BROWSER_DISPLAY_NAME_INVALID", "Nome do dispositivo longo demais.");
		}
		return value;
	}

	private static BrowserNodeLimits requireLimits(BrowserNodeLimits limits) {
		if (limits == null) {
			throw new ApiException(400, "BROWSER_LIMITS_INVALID",
				"Limites explicitos sao obrigatorios: armazenamento, banda, processamento e armazenamento cooperativo.");
		}
		validateStorage(limits.storageMb());
		validateBandwidth(limits.bandwidthMbps());
		return limits;
	}

	private static int validateStorage(int storageMb) {
		if (storageMb < 0 || storageMb > MAX_STORAGE_MB) {
			throw new ApiException(400, "BROWSER_LIMITS_INVALID",
				"Limite de armazenamento fora da faixa permitida (0 a " + MAX_STORAGE_MB + " MB).");
		}
		return storageMb;
	}

	private static int validateBandwidth(int bandwidthMbps) {
		if (bandwidthMbps < 0 || bandwidthMbps > MAX_BANDWIDTH_MBPS) {
			throw new ApiException(400, "BROWSER_LIMITS_INVALID",
				"Limite de banda fora da faixa permitida (0 a " + MAX_BANDWIDTH_MBPS + " Mbps).");
		}
		return bandwidthMbps;
	}

	private static Map<String, Boolean> sanitizeCapabilities(Map<String, Boolean> declared) {
		if (declared == null || declared.isEmpty()) {
			return Map.of();
		}
		Map<String, Boolean> sanitized = new TreeMap<>();
		for (Map.Entry<String, Boolean> entry : declared.entrySet()) {
			if (entry.getKey() == null || !KNOWN_CAPABILITIES.contains(entry.getKey())) {
				throw new ApiException(400, "BROWSER_CAPABILITY_INVALID",
					"Capacidade declarada desconhecida: " + entry.getKey());
			}
			if (entry.getValue() == null) {
				throw new ApiException(400, "BROWSER_CAPABILITY_INVALID",
					"Capacidade declarada sem valor booleano.");
			}
			sanitized.put(entry.getKey(), entry.getValue());
		}
		return sanitized;
	}

	private String capabilitiesJson(Map<String, Boolean> capabilities) {
		if (capabilities == null || capabilities.isEmpty()) {
			return null;
		}
		try {
			return objectMapper.writeValueAsString(new TreeMap<>(capabilities));
		}
		catch (RuntimeException failure) {
			throw new IllegalStateException("Falha ao serializar capacidades do navegador.", failure);
		}
	}

	private static String sanitizeRuntimeVersion(String raw) {
		String value = trimToNull(raw);
		if (value == null) {
			return null;
		}
		if (value.length() > MAX_RUNTIME_VERSION) {
			throw new ApiException(400, "BROWSER_RUNTIME_VERSION_INVALID", "Versao do runtime longa demais.");
		}
		return value;
	}

	private Instant now() {
		// timestamp(3) nos dois bancos: truncar aqui garante que o payload assinado reconstruído
		// depois do banco seja idêntico ao que o dispositivo recebeu.
		return clock.instant().truncatedTo(ChronoUnit.MILLIS);
	}

	private String randomSecret(int bytes) {
		byte[] raw = new byte[bytes];
		random.nextBytes(raw);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
	}

	private static String shortId(String nodeId) {
		String bare = nodeId.replace("-", "").replace("_", "");
		return bare.length() <= NODE_ID_SLICE ? bare : bare.substring(0, NODE_ID_SLICE);
	}

	private static String trimToNull(String value) {
		if (value == null) {
			return null;
		}
		String trimmed = value.trim();
		return trimmed.isEmpty() ? null : trimmed;
	}

	public record RegisterCommand(String displayName, Map<String, Object> publicKey, String challengeId,
			String signature, String runtimeVersion, BrowserNodeLimits limits, Map<String, Boolean> capabilities) {
	}

	public record ChallengeIssued(String challengeId, String purpose, String nonce, String nodeId,
			String keyThumbprint, String expiresAt, String payload) {
	}

	public record IssuedCredential(String token, String prefix, String expiresAt) {
	}

	public record Registration(String nodeId, String status, String keyThumbprint, Map<String, String> publicKey,
			IssuedCredential credential, BrowserNodeLimits limits, Map<String, Boolean> capabilities,
			String createdAt) {
	}

	public record OwnedBrowserNode(BrowserNodeRecord node, Instant credentialExpiresAt) {
	}

	private record AuthenticatedCredential(BrowserNodeRecord node, BrowserNodeAuthRepository.CredentialRecord credential) {
	}
}
