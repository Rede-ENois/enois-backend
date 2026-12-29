package com.socialcoisa.rede.network.application;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.network.application.port.out.NetworkNodeRepository;
import com.socialcoisa.rede.network.domain.BrowserAvailability;
import com.socialcoisa.rede.network.domain.NetworkNode;
import com.socialcoisa.rede.network.domain.NodeStatus;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Diretório de dispositivos {@code BROWSER} para o painel de moderação e para a descoberta.
 *
 * <p>Separa o que o Control Plane sabe do dispositivo (estado, dono, último contato) da
 * disponibilidade classificada (ativa/background/offline/revogada), que depende do heartbeat e da
 * janela de "vivo" — e nada disto expõe chave nem credencial.</p>
 */
@Service
public class BrowserDirectoryService {

	/** Tamanho padrão da página do diretório. */
	static final int DEFAULT_LIST_LIMIT = 200;
	/** Teto da página do diretório: nunca devolve tudo de uma vez. */
	static final int MAX_LIST_LIMIT = 1000;

	private final NetworkNodeRepository nodes;
	private final Clock clock;
	private final long staleAfterSeconds;

	BrowserDirectoryService(NetworkNodeRepository nodes, Clock clock,
			@org.springframework.beans.factory.annotation.Value(
				"${rede.network.node-stale-seconds:180}") long staleSeconds) {
		this.nodes = nodes;
		this.clock = clock;
		this.staleAfterSeconds = Math.max(30, staleSeconds);
	}

	/**
	 * Lista os dispositivos {@code BROWSER} com a disponibilidade classificada, para o painel de
	 * moderação ver quem está no ar e quem está fora.
	 *
	 * <p>Não expõe chave pública nem thumbprint: o diretório é sobre quem está disponível, não
	 * sobre como autenticar. O thumbprint fica nas rotas do próprio dispositivo.</p>
	 */
	@Transactional(readOnly = true)
	public List<BrowserDirectoryEntry> list(int limit) {
		limit = Math.min(Math.max(limit, 1), MAX_LIST_LIMIT);
		Instant now = clock.instant();
		return nodes.listBrowser(limit).stream()
			.map(node -> BrowserDirectoryEntry.of(node, now, staleAfterSeconds))
			.toList();
	}

	/**
	 * Dispositivos {@code BROWSER} com disponibilidade {@code ACTIVE}, para a descoberta de pares:
	 * só quem está no ar pode ser sinalizado.
	 *
	 * <p>É leitura pública de propósito (o runtime do navegador consulta sem sessão), mas filtra
	 * por tipo e disponibilidade — não devolve nenhum nó que não possa participar.</p>
	 */
	@Transactional(readOnly = true)
	public List<BrowserDirectoryEntry> discoverable() {
		Instant now = clock.instant();
		return nodes.listBrowser(DEFAULT_LIST_LIMIT).stream()
			.map(node -> BrowserDirectoryEntry.of(node, now, staleAfterSeconds))
			.filter(entry -> entry.availability().equals(BrowserAvailability.ACTIVE))
			.toList();
	}

	/**
	 * Suspende um dispositivo {@code BROWSER} por decisão administrativa. A reversão é feita pelo
	 * próprio dono (reativação), não por esta porta — o admin só tira do ar.
	 */
	@Transactional
	public BrowserDirectoryEntry suspend(String nodeId, String actorId) {
		NetworkNode node = requireBrowser(nodeId);
		if (node.status() == NodeStatus.REVOKED) {
			throw new ApiException(409, "BROWSER_NODE_REVOKED", "Dispositivo revogado não muda.");
		}
		nodes.updateStatus(nodeId, NodeStatus.SUSPENDED, actorId, clock.instant());
		return view(nodeId, requireBrowser(nodeId), clock.instant());
	}

	/**
	 * Retorna um dispositivo {@code BROWSER} suspenso ao balanceamento. Reversível pelo dono na
	 * própria conta; esta porta é só do admin para colocar de volta.
	 */
	@Transactional
	public BrowserDirectoryEntry resume(String nodeId, String actorId) {
		NetworkNode node = requireBrowser(nodeId);
		if (node.status() != NodeStatus.SUSPENDED) {
			throw new ApiException(409, "BROWSER_NOT_SUSPENDED",
				"Só dispositivo suspenso pode ser retomado.");
		}
		nodes.updateStatus(nodeId, NodeStatus.ACTIVE, actorId, clock.instant());
		return view(nodeId, requireBrowser(nodeId), clock.instant());
	}

	/**
	 * Quarentena um dispositivo {@code BROWSER} por decisão administrativa, com janela de revisão.
	 */
	@Transactional
	public BrowserDirectoryEntry quarantine(String nodeId, String reason, Instant until,
			String actorId) {
		NetworkNode node = requireBrowser(nodeId);
		if (node.status() == NodeStatus.REVOKED) {
			throw new ApiException(409, "BROWSER_NODE_REVOKED", "Dispositivo revogado não muda.");
		}
		if (until == null || !until.isAfter(clock.instant())) {
			throw new ApiException(400, "BROWSER_QUARANTINE_WINDOW_INVALID",
				"A janela de revisão precisa ser futura.");
		}
		nodes.updateStatus(nodeId, NodeStatus.QUARANTINED, actorId, clock.instant());
		nodes.quarantine(nodeId, reason, until);
		return view(nodeId, requireBrowser(nodeId), clock.instant());
	}

	private NetworkNode requireBrowser(String nodeId) {
		NetworkNode node = nodes.findById(nodeId)
			.orElseThrow(() -> new ApiException(404, "BROWSER_NODE_UNKNOWN",
				"Dispositivo não encontrado."));
		if (node.isBrowser() == false) {
			throw new ApiException(404, "BROWSER_NODE_UNKNOWN", "Dispositivo não encontrado.");
		}
		return node;
	}

	private BrowserDirectoryEntry view(String nodeId, NetworkNode node, Instant now) {
		return BrowserDirectoryEntry.of(node, now, staleAfterSeconds);
	}

	/**
	 * Uma linha do diretório: o que o admin vê e o que a descoberta expõe.
	 */
	public record BrowserDirectoryEntry(String nodeId, String displayName, String ownerUserId,
			String status, String availability, Instant lastSeenAt, boolean alive,
			String runtimeVersion, String region) {

		static BrowserDirectoryEntry of(NetworkNode node, Instant now, long staleAfterSeconds) {
			var availability = BrowserAvailability.of(node.id(), node.status(),
				node.lastSeenAt(), now, staleAfterSeconds);
			return new BrowserDirectoryEntry(node.id(), node.displayName(), node.ownerUserId(),
				node.status().name(), availability.availability(), node.lastSeenAt(),
				availability.alive(), node.runtimeVersion(), node.region());
		}
	}
}
