package com.socialcoisa.rede.network.application;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.network.application.port.out.BrowserPermissionRepository;
import com.socialcoisa.rede.network.domain.BrowserNodeRecord;
import com.socialcoisa.rede.network.domain.BrowserPermissionRecord;
import com.socialcoisa.rede.network.domain.BrowserPermissionScope;
import com.socialcoisa.rede.network.domain.NodeStatus;
import com.socialcoisa.rede.shared.audit.AuditTrail;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Security Plane do nó {@code BROWSER} (etapa D): permissões temporárias de escopo fechado.
 *
 * <p>Capability declarada e consentimento do dono são <b>pré-requisitos</b>, nunca permissão: sem
 * uma concessão explícita do dono, com validade curta e geração atual, o dispositivo não executa
 * tarefa nem armazena fragmento. Cada concessão nova supera a anterior do mesmo escopo (geração
 * monotônica) e cada operação consome um uso único contra replay. Revogar o dispositivo ou
 * desligar o consentimento derruba as permissões em cascata na mesma transação.</p>
 */
@Service
public class BrowserPermissionService {

	static final int DEFAULT_TTL_SECONDS = 300;
	static final int MIN_TTL_SECONDS = 30;
	static final int MAX_TTL_SECONDS = 900;
	private static final int MAX_LIST = 200;
	private static final Pattern USE_NONCE = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");

	private final BrowserNodeService browserNodeService;
	private final BrowserPermissionRepository permissions;
	private final AuditTrail audit;
	private final Clock clock;

	BrowserPermissionService(BrowserNodeService browserNodeService, BrowserPermissionRepository permissions,
			AuditTrail audit, Clock clock) {
		this.browserNodeService = browserNodeService;
		this.permissions = permissions;
		this.audit = audit;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public List<BrowserPermissionRecord> listOwned(String ownerUserId, String nodeId) {
		browserNodeService.getOwned(ownerUserId, nodeId);
		return permissions.listByNode(nodeId, MAX_LIST);
	}

	/** Concede permissão temporária a um dispositivo do próprio dono. */
	@Transactional
	public BrowserPermissionRecord grant(String ownerUserId, String nodeId, String scopeRaw, Integer ttlSecondsRaw) {
		BrowserNodeRecord node = browserNodeService.getOwned(ownerUserId, nodeId).node();
		requireUsableNode(node);
		BrowserPermissionScope scope = parseScope(scopeRaw);
		int ttlSeconds = ttlSecondsRaw == null ? DEFAULT_TTL_SECONDS : ttlSecondsRaw;
		if (ttlSeconds < MIN_TTL_SECONDS || ttlSeconds > MAX_TTL_SECONDS) {
			throw new ApiException(400, "BROWSER_PERMISSION_TTL_INVALID",
				"Validade fora da faixa permitida (" + MIN_TTL_SECONDS + " a " + MAX_TTL_SECONDS + " segundos).");
		}
		requireScopeEligible(node, scope);
		Instant now = now();
		// A concessão nova supera a anterior do mesmo escopo; a geração só cresce.
		permissions.revokeAllByScope(nodeId, scope.name(), ownerUserId, "SUPERSEDED", now);
		long generation = permissions.maxGeneration(nodeId, scope.name()) + 1;
		BrowserPermissionRecord permission = new BrowserPermissionRecord(NodeIds.next("bp"), nodeId, ownerUserId,
			scope.name(), generation, node.keyThumbprint(), now.plusSeconds(ttlSeconds), null, null, null, now);
		try {
			permissions.insert(permission);
		}
		catch (DataIntegrityViolationException conflict) {
			throw new ApiException(409, "BROWSER_PERMISSION_CONFLICT",
				"Outra concessao simultanea para o mesmo escopo; tente novamente.");
		}
		audit.record(ownerUserId, "BROWSER_PERMISSION_GRANTED", nodeId,
			"{\"permissionId\":\"" + permission.id() + "\",\"scope\":\"" + scope.name() + "\",\"generation\":"
				+ generation + ",\"expiresAt\":\"" + permission.expiresAt() + "\"}");
		return permission;
	}

	/** Revoga uma permissão do próprio dispositivo; idempotente em permissão já encerrada. */
	@Transactional
	public BrowserPermissionRecord revokeOwned(String ownerUserId, String nodeId, String permissionIdRaw) {
		browserNodeService.getOwned(ownerUserId, nodeId);
		BrowserPermissionRecord permission = requireOwnedPermission(ownerUserId, nodeId, permissionIdRaw);
		if (permission.revoked()) {
			return permission;
		}
		Instant now = now();
		int changed = permissions.revokeById(permission.id(), ownerUserId, "OWNER_REVOKED", now);
		if (changed > 0) {
			audit.record(ownerUserId, "BROWSER_PERMISSION_REVOKED", nodeId,
				"{\"permissionId\":\"" + permission.id() + "\",\"scope\":\"" + permission.scope()
					+ "\",\"generation\":" + permission.generation() + ",\"reason\":\"OWNER_REVOKED\"}");
		}
		return permissions.findById(permission.id())
			.orElseThrow(() -> new ApiException(404, "BROWSER_PERMISSION_UNKNOWN", "Permissao nao encontrada."));
	}

	/** Lista as permissões do dispositivo autenticado pela credencial bearer curta. */
	@Transactional(readOnly = true)
	public List<BrowserPermissionRecord> listForDevice(String credentialToken) {
		BrowserNodeRecord node = browserNodeService.requireCredentialNode(credentialToken);
		return permissions.listByNode(node.nodeId(), MAX_LIST);
	}

	/**
	 * Consome um uso único da permissão. O dispositivo precisa apresentar a credencial bearer, a
	 * permissão do próprio nó, o escopo e a geração exatos; o nonce é a chave de idempotência
	 * contra replay — repetir o mesmo nonce na mesma permissão é sempre conflito.
	 */
	@Transactional
	public Consumed consume(String credentialToken, String permissionIdRaw, String scopeRaw, Long generationRaw,
			String useNonceRaw) {
		String permissionId = trimToNull(permissionIdRaw);
		if (permissionId == null) {
			throw new ApiException(400, "BROWSER_PERMISSION_REQUIRED", "permissionId obrigatorio.");
		}
		BrowserPermissionScope scope = parseScope(scopeRaw);
		if (generationRaw == null || generationRaw < 1) {
			throw new ApiException(400, "BROWSER_PERMISSION_REQUIRED", "generation obrigatoria.");
		}
		String useNonce = trimToNull(useNonceRaw);
		if (useNonce == null || !USE_NONCE.matcher(useNonce).matches()) {
			throw new ApiException(400, "BROWSER_PERMISSION_USE_INVALID",
				"useNonce obrigatorio (1 a 128 caracteres entre letras, numeros, ponto, dois pontos, hifen e sublinhado).");
		}
		BrowserNodeRecord node = browserNodeService.requireCredentialNode(credentialToken);
		BrowserPermissionRecord permission = permissions.findById(permissionId)
			.filter(found -> found.nodeId().equals(node.nodeId()) && found.ownerUserId().equals(node.ownerUserId()))
			.orElseThrow(() -> new ApiException(404, "BROWSER_PERMISSION_UNKNOWN", "Permissao nao encontrada."));
		if (!permission.scope().equals(scope.name())) {
			throw new ApiException(403, "BROWSER_PERMISSION_SCOPE_DENIED",
				"Permissao nao vale para este escopo.");
		}
		if (permission.generation() != generationRaw) {
			throw new ApiException(409, "BROWSER_PERMISSION_STALE", "Geracao da permissao divergente.");
		}
		if (permission.revoked()) {
			if ("SUPERSEDED".equals(permission.revokedReason())) {
				throw new ApiException(409, "BROWSER_PERMISSION_STALE",
					"Permissao superada por uma concessao mais nova.");
			}
			throw new ApiException(403, "BROWSER_PERMISSION_REVOKED", "Permissao revogada.");
		}
		Instant now = now();
		if (permission.expired(now)) {
			throw new ApiException(409, "BROWSER_PERMISSION_EXPIRED", "Permissao expirada; peca outra ao dono.");
		}
		// Rechecagem defensiva: mesmo que uma linha inconsistente escape da cascata, consentimento
		// desligado ou capability ausente nunca autorizam operação.
		requireScopeEligible(node, scope);
		try {
			permissions.insertUse(new BrowserPermissionRepository.UseRecord(NodeIds.next("bpu"), permission.id(),
				node.nodeId(), scope.name(), permission.generation(), useNonce, now));
		}
		catch (DataIntegrityViolationException replay) {
			throw new ApiException(409, "BROWSER_PERMISSION_REPLAY",
				"Uso ja consumido; operacao repetida bloqueada.");
		}
		audit.record(node.nodeId(), "BROWSER_PERMISSION_CONSUMED", permission.id(),
			"{\"scope\":\"" + scope.name() + "\",\"generation\":" + permission.generation() + "}");
		String isoNow = now.toString();
		return new Consumed(permission.id(), node.nodeId(), scope.name(), permission.generation(),
			permission.expiresAt().toString(), useNonce, isoNow, isoNow);
	}

	private BrowserPermissionRecord requireOwnedPermission(String ownerUserId, String nodeId, String permissionIdRaw) {
		String permissionId = trimToNull(permissionIdRaw);
		if (permissionId == null) {
			throw new ApiException(404, "BROWSER_PERMISSION_UNKNOWN", "Permissao nao encontrada.");
		}
		return permissions.findById(permissionId)
			.filter(found -> found.nodeId().equals(nodeId) && found.ownerUserId().equals(ownerUserId))
			.orElseThrow(() -> new ApiException(404, "BROWSER_PERMISSION_UNKNOWN", "Permissao nao encontrada."));
	}

	private void requireScopeEligible(BrowserNodeRecord node, BrowserPermissionScope scope) {
		Map<String, Boolean> capabilities = browserNodeService.capabilitiesOf(node);
		if (scope == BrowserPermissionScope.TASK_EXECUTE) {
			if (!node.processingEnabled()) {
				throw new ApiException(409, "BROWSER_PERMISSION_CONSENT_REQUIRED",
					"Processamento cooperativo desligado pelo dono.");
			}
			if (!Boolean.TRUE.equals(capabilities.get("webWorker"))
					|| !Boolean.TRUE.equals(capabilities.get("webCrypto"))) {
				throw new ApiException(409, "BROWSER_PERMISSION_CAPABILITY_MISSING",
					"Dispositivo nao declarou webWorker e webCrypto.");
			}
			return;
		}
		if (!node.storageEnabled() || node.storageMb() <= 0) {
			throw new ApiException(409, "BROWSER_PERMISSION_CONSENT_REQUIRED",
				"Armazenamento cooperativo desligado ou sem cota.");
		}
		if (!Boolean.TRUE.equals(capabilities.get("indexedDb"))) {
			throw new ApiException(409, "BROWSER_PERMISSION_CAPABILITY_MISSING",
				"Dispositivo nao declarou indexedDb.");
		}
	}

	private static void requireUsableNode(BrowserNodeRecord node) {
		if (node.status() == NodeStatus.REVOKED) {
			throw new ApiException(409, "BROWSER_NODE_REVOKED", "Dispositivo revogado.");
		}
		if (node.status() != NodeStatus.ACTIVE) {
			throw new ApiException(403, "BROWSER_NODE_INACTIVE", "Dispositivo nao esta ativo.");
		}
	}

	private static BrowserPermissionScope parseScope(String raw) {
		return BrowserPermissionScope.parse(raw)
			.orElseThrow(() -> new ApiException(400, "BROWSER_PERMISSION_SCOPE_INVALID",
				"Escopo de permissao invalido."));
	}

	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.MILLIS);
	}

	private static String trimToNull(String value) {
		if (value == null) {
			return null;
		}
		String trimmed = value.trim();
		return trimmed.isEmpty() ? null : trimmed;
	}

	public record Consumed(String permissionId, String nodeId, String scope, long generation, String expiresAt,
			String useNonce, String usedAt, String serverTime) {
	}
}
