package com.socialcoisa.rede.network.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.network.application.port.out.BrowserNodeRepository;
import com.socialcoisa.rede.network.application.port.out.BrowserSignalRepository;
import com.socialcoisa.rede.network.domain.BrowserDeviceKey;
import com.socialcoisa.rede.network.domain.BrowserNodeRecord;
import com.socialcoisa.rede.network.domain.BrowserSignalKind;
import com.socialcoisa.rede.network.domain.NodeStatus;
import com.socialcoisa.rede.shared.web.ApiException;

import tools.jackson.databind.ObjectMapper;

/**
 * Sinalização WebRTC (etapa F) e descoberta de pares entre dispositivos {@code BROWSER}.
 *
 * <p>O Control Plane continua sendo a autoridade: ambos os lados apresentam a credencial bearer
 * curta do próprio dispositivo, o alvo precisa estar {@code ACTIVE} com heartbeat recente e ter
 * declarado {@code webRtc}. O que passa por aqui é só oferta/resposta SDP e candidato ICE, com
 * tamanho limitado e TTL curto; dado de aplicação nunca é roteado pelo Control Plane — depois do
 * handshake (que prova posse da chave do dispositivo dos dois lados), o tráfego vai direto pelo
 * Data Channel ou, quando o ICE escolhe relay, pelo servidor TURN configurado no navegador.</p>
 *
 * <p>A lista de pares devolve a chave pública do dispositivo porque o handshake mútuo precisa dela
 * para verificar a assinatura do outro lado; o Control Plane é a raiz de confiança da autorização,
 * e a chave pública não é segredo. Nenhuma chave privada ou credencial é exposta.</p>
 */
@Service
public class BrowserSignalingService {

	/** Vida curta do sinal: oferta/ICE perdido não vira fila eterna. */
	static final Duration SIGNAL_TTL = Duration.ofSeconds(120);

	/** Teto do SDP ou candidato serializado; acima disso é abuso, não negociação. */
	static final int MAX_PAYLOAD_CHARS = 32 * 1024;

	/** Teto de sinais pendentes por destinatário para um remetente não inundar a caixa. */
	static final int MAX_PENDING_SIGNALS = 100;

	/** Teto de pares devolvidos pela descoberta e de sinais por consulta. */
	static final int MAX_PEERS = 200;

	private static final int MAX_POLL = 100;

	/** Sessão P2P gerada pelo iniciador: id opaco, nunca dado pessoal. */
	private static final Pattern SESSION_ID = Pattern.compile("[A-Za-z0-9_-]{16,64}");

	private final BrowserNodeService browserNodes;
	private final BrowserNodeRepository browserNodeRepository;
	private final BrowserSignalRepository signals;
	private final ObjectMapper objectMapper;
	private final Clock clock;
	private final long staleAfterSeconds;

	BrowserSignalingService(BrowserNodeService browserNodes, BrowserNodeRepository browserNodeRepository,
			BrowserSignalRepository signals, ObjectMapper objectMapper, Clock clock,
			@Value("${rede.network.node-stale-seconds:180}") long staleSeconds) {
		this.browserNodes = browserNodes;
		this.browserNodeRepository = browserNodeRepository;
		this.signals = signals;
		this.objectMapper = objectMapper;
		this.clock = clock;
		this.staleAfterSeconds = Math.max(30, staleSeconds);
	}

	/**
	 * Pares {@code BROWSER} ativos, com heartbeat recente e {@code webRtc} declarado, exceto o
	 * próprio chamador. Sem heartbeat recente, o cabeça de fila não é oferecido a ninguém.
	 */
	@Transactional(readOnly = true)
	public List<PeerView> listPeers(String credentialToken) {
		BrowserNodeRecord caller = browserNodes.requireCredentialNode(credentialToken);
		Instant now = clock.instant();
		Instant cutoff = now.minusSeconds(staleAfterSeconds);
		return browserNodeRepository.listAvailableBrowsers(cutoff, MAX_PEERS + 1).stream()
			.filter(peer -> !peer.nodeId().equals(caller.nodeId()))
			.filter(this::supportsWebRtc)
			.limit(MAX_PEERS)
			.map(this::peerView)
			.toList();
	}

	/**
	 * Um par específico pela autorização do handshake: só responde se for outro dispositivo
	 * {@code BROWSER} ativo, vivo e com {@code webRtc}. Quem não está autorizado recebe 403 sem a
	 * chave pública.
	 */
	@Transactional(readOnly = true)
	public PeerView getPeer(String credentialToken, String peerNodeId) {
		BrowserNodeRecord caller = browserNodes.requireCredentialNode(credentialToken);
		return peerView(requireAuthorizedPeer(caller, peerNodeId, clock.instant()));
	}

	/**
	 * Envia um sinal a um par autorizado. O sinal fica na caixa do destinatário até ser confirmado
	 * ou expirar; o remetente nunca recebe o sinal de volta.
	 */
	@Transactional
	public BrowserSignalRepository.SignalRecord sendSignal(String credentialToken, String toNodeId,
			String sessionId, String kindRaw, String payload) {
		BrowserNodeRecord caller = browserNodes.requireCredentialNode(credentialToken);
		Instant now = clock.instant();
		String session = requireSessionId(sessionId);
		BrowserSignalKind kind = parseKind(kindRaw);
		String cleanPayload = requirePayload(payload);
		BrowserNodeRecord target = requireAuthorizedPeer(caller, toNodeId, now);
		signals.deleteExpired(now);
		if (signals.countPending(target.nodeId(), now) >= MAX_PENDING_SIGNALS) {
			throw new ApiException(429, "BROWSER_SIGNAL_QUEUE_FULL",
				"Caixa de sinalizacao do par cheia; aguarde ele consumir ou os sinais expirarem.");
		}
		BrowserSignalRepository.SignalRecord signal = new BrowserSignalRepository.SignalRecord(
			NodeIds.next("nbs"), caller.nodeId(), target.nodeId(), session, kind.name(), cleanPayload,
			now, now.plus(SIGNAL_TTL));
		signals.insert(signal);
		return signal;
	}

	/** Sinais ainda válidos do dispositivo autenticado, opcionalmente filtrados por sessão. */
	@Transactional(readOnly = true)
	public List<BrowserSignalRepository.SignalRecord> pollSignals(String credentialToken, String sessionId) {
		BrowserNodeRecord caller = browserNodes.requireCredentialNode(credentialToken);
		String session = sessionId == null || sessionId.isBlank() ? null : requireSessionId(sessionId);
		return signals.listPending(caller.nodeId(), session, clock.instant(), MAX_POLL);
	}

	/** Confirma a retirada do sinal; só o destinatário pode apagar o que recebeu. */
	@Transactional
	public void ackSignal(String credentialToken, String signalId) {
		BrowserNodeRecord caller = browserNodes.requireCredentialNode(credentialToken);
		String id = signalId == null ? null : signalId.trim();
		if (id == null || id.isEmpty() || signals.deleteForTarget(id, caller.nodeId()) == 0) {
			throw new ApiException(404, "BROWSER_SIGNAL_UNKNOWN", "Sinal desconhecido ou ja consumido.");
		}
	}

	private BrowserNodeRecord requireAuthorizedPeer(BrowserNodeRecord caller, String peerNodeIdRaw, Instant now) {
		String peerNodeId = peerNodeIdRaw == null ? null : peerNodeIdRaw.trim();
		if (peerNodeId == null || peerNodeId.isEmpty()) {
			throw new ApiException(400, "BROWSER_SIGNAL_INVALID", "Destinatario ausente.");
		}
		if (peerNodeId.equals(caller.nodeId())) {
			throw new ApiException(400, "BROWSER_SIGNAL_SELF", "Nao ha sinalizacao para o proprio dispositivo.");
		}
		BrowserNodeRecord peer = browserNodeRepository.findByNodeId(peerNodeId)
			.orElseThrow(() -> new ApiException(404, "BROWSER_PEER_UNKNOWN", "Par nao encontrado."));
		if (peer.status() != NodeStatus.ACTIVE) {
			throw new ApiException(403, "BROWSER_PEER_NOT_AUTHORIZED", "Par nao esta autorizado a participar.");
		}
		boolean alive = peer.lastSeenAt() != null && peer.lastSeenAt().isAfter(now.minusSeconds(staleAfterSeconds));
		if (!alive) {
			throw new ApiException(403, "BROWSER_PEER_NOT_AUTHORIZED", "Par sem heartbeat recente.");
		}
		if (!supportsWebRtc(peer)) {
			throw new ApiException(409, "BROWSER_PEER_UNSUPPORTED", "Par nao declarou WebRTC.");
		}
		return peer;
	}

	private boolean supportsWebRtc(BrowserNodeRecord peer) {
		return Boolean.TRUE.equals(browserNodes.capabilitiesOf(peer).get("webRtc"));
	}

	private PeerView peerView(BrowserNodeRecord peer) {
		BrowserDeviceKey key = peer.deviceKey();
		return new PeerView(peer.nodeId(), peer.displayName(), key.publicJwk(), key.thumbprint(),
			browserNodes.capabilitiesOf(peer), peer.runtimeVersion(), peer.lastSeenAt());
	}

	private static String requireSessionId(String raw) {
		String session = raw == null ? null : raw.trim();
		if (session == null || !SESSION_ID.matcher(session).matches()) {
			throw new ApiException(400, "BROWSER_SIGNAL_INVALID", "Sessao P2P invalida.");
		}
		return session;
	}

	private static BrowserSignalKind parseKind(String raw) {
		try {
			return BrowserSignalKind.parse(raw);
		}
		catch (IllegalArgumentException invalid) {
			throw new ApiException(400, "BROWSER_SIGNAL_INVALID", invalid.getMessage());
		}
	}

	private String requirePayload(String raw) {
		if (raw == null || raw.isBlank()) {
			throw new ApiException(400, "BROWSER_SIGNAL_INVALID", "Payload do sinal ausente.");
		}
		if (raw.length() > MAX_PAYLOAD_CHARS) {
			throw new ApiException(400, "BROWSER_SIGNAL_INVALID", "Payload do sinal grande demais.");
		}
		try {
			var parsed = objectMapper.readTree(raw);
			if (parsed == null || !parsed.isObject()) {
				throw new ApiException(400, "BROWSER_SIGNAL_INVALID", "Payload do sinal deve ser um objeto JSON.");
			}
		}
		catch (ApiException invalid) {
			throw invalid;
		}
		catch (RuntimeException invalid) {
			throw new ApiException(400, "BROWSER_SIGNAL_INVALID", "Payload do sinal nao e JSON valido.");
		}
		return raw;
	}

	/** Visão pública de um par autorizado: identidade de chave para o handshake, sem segredo. */
	public record PeerView(String nodeId, String displayName, Map<String, String> publicKey, String keyThumbprint,
			Map<String, Boolean> capabilities, String runtimeVersion, Instant lastSeenAt) {
	}
}
