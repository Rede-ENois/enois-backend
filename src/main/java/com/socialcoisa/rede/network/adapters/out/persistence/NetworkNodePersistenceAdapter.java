package com.socialcoisa.rede.network.adapters.out.persistence;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import com.socialcoisa.rede.network.application.port.out.NetworkNodeRepository;
import com.socialcoisa.rede.network.domain.NetworkNode;
import com.socialcoisa.rede.network.domain.NodeProfile;
import com.socialcoisa.rede.network.domain.NodeStatus;

@Repository
class NetworkNodePersistenceAdapter implements NetworkNodeRepository {

	private final SpringDataNetworkNodeJpaRepository repository;

	NetworkNodePersistenceAdapter(SpringDataNetworkNodeJpaRepository repository) {
		this.repository = repository;
	}

	@Override
	public Optional<NetworkNode> findById(String id) {
		return repository.findById(id).map(NetworkNodeJpaEntity::toDomain);
	}

	@Override
	public List<NetworkNode> list(int limit) {
		return repository.listRecent(PageRequest.ofSize(limit))
			.stream()
			.map(NetworkNodeJpaEntity::toDomain)
			.toList();
	}

	@Override
	public List<NetworkNode> listByOwner(String ownerUserId, int limit) {
		return repository.listByOwner(ownerUserId, PageRequest.ofSize(limit))
			.stream()
			.map(NetworkNodeJpaEntity::toDomain)
			.toList();
	}

	@Override
	public void create(String id, String displayName, String ownerUserId, List<NodeProfile> profiles, String region,
			String country, int cpuCores, int memoryMb, int diskMb, int bandwidthMbps, Instant now) {
		// saveAndFlush, não save: o enroll grava o nó e, na MESMA transação, a linha de responsável
		// — que tem chave estrangeira para o nó. Com `save`, o insert do nó ficaria pendente no
		// contexto de persistência e o insert do responsável chegaria antes dele, falhando na FK.
		// O flush fixa a ordem que a chave exige.
		repository.saveAndFlush(new NetworkNodeJpaEntity(id, displayName, ownerUserId,
			NodeStatus.PENDING_APPROVAL.name(), NetworkNodeJpaEntity.NodeProfilesCsv.join(profiles), cpuCores,
			memoryMb, diskMb, bandwidthMbps, region, country, now));
	}

	@Override
	public void updateStatus(String id, NodeStatus status, String actorId, Instant now) {
		if (status == NodeStatus.ACTIVE) {
			repository.approve(id, status.name(), actorId, now);
			return;
		}
		if (status == NodeStatus.REVOKED) {
			repository.revoke(id, status.name(), now);
			return;
		}
		repository.changeStatus(id, status.name(), now);
	}

	@Override
	public void updateContract(String id, int cpuCores, int memoryMb, int diskMb, int bandwidthMbps,
			List<NodeProfile> profiles, Instant now) {
		repository.updateContract(id, cpuCores, memoryMb, diskMb, bandwidthMbps,
			NetworkNodeJpaEntity.NodeProfilesCsv.join(profiles), now);
	}

	@Override
	public void observeIp(String id, String ip, Instant now) {
		// Ordem importa: a marca é decidida contra o endereço ANTIGO.
		repository.markIpChanged(id, ip, now);
		repository.setObservedIp(id, ip);
	}

	@Override
	public void observeExecutorTaskTypes(String id, java.util.List<String> taskTypes, Instant now) {
		// JSON array sempre, inclusive vazio: `[]` é "declarou não conseguir nada" e é respeitado
		// pelo despacho; a coluna fica nula só para quem nunca declarou.
		repository.setExecutorTaskTypes(id,
			taskTypes.stream().map(tipo -> "\"" + tipo + "\"").collect(java.util.stream.Collectors.joining(",",
				"[", "]")));
	}

	@Override
	public void touchConfig(String id, Instant now) {
		repository.touchConfig(id, now);
	}

	@Override
	public void touch(String id, String runtimeVersion, Double cpuPercent, Integer memoryMb,
			Integer memoryAvailableMb, Integer runningTasks, Long diskFreeMb, Long diskTotalMb, Double diskIops,
			Double diskLatencyMs, BigDecimal temperatureC, Long contentUsedMb, Long bytesInMb, Long bytesOutMb,
			Instant now) {
		repository.heartbeat(id, runtimeVersion, cpuPercent, memoryMb, memoryAvailableMb, runningTasks, diskFreeMb,
			diskTotalMb, diskIops, diskLatencyMs, temperatureC, contentUsedMb, bytesInMb, bytesOutMb, now);
	}

	@Override
	public long countByStatus(NodeStatus status) {
		return repository.countServerByStatus(status.name());
	}

	@Override
	public List<NetworkNode> findCandidates(Instant seenAfter, int limit) {
		return repository.findCandidates(seenAfter, PageRequest.ofSize(limit))
			.stream()
			.map(NetworkNodeJpaEntity::toDomain)
			.toList();
	}

	@Override
	public List<NetworkNode> findCandidatesForUpdate(Instant seenAfter, int limit) {
		return repository.findCandidatesForUpdate(seenAfter, PageRequest.ofSize(limit))
			.stream()
			.map(NetworkNodeJpaEntity::toDomain)
			.toList();
	}

	@Override
	public List<NetworkNode> listBrowser(int limit) {
		return repository.listBrowser(PageRequest.ofSize(limit))
			.stream()
			.map(NetworkNodeJpaEntity::toDomain)
			.toList();
	}

	@Override
	public void recordOutcome(String id, boolean success, Long latencyMs) {
		repository.recordOutcome(id, success, latencyMs);
	}

	@Override
	public void quarantine(String id, String reason, Instant until) {
		repository.quarantine(id, reason, until);
	}

	@Override
	public void release(String id) {
		repository.release(id);
	}

	@Override
	public Optional<NetworkNodeRepository.ConfigStamp> configStamp(String id) {
		// Linha anterior à V313 pode estar sem o carimbo: o instante em que o nó passou a existir de
		// fato é a melhor resposta que não inventa data — a permissão vale desde que ele entrou.
		return repository.findById(id)
			.map(entity -> new NetworkNodeRepository.ConfigStamp(entity.configVersion(),
				entity.configIssuedAt() != null ? entity.configIssuedAt() : entity.createdAt()));
	}

	@Override
	public List<NetworkNode> findQuarantineExpired(Instant now, int limit) {
		return repository.findQuarantineExpired(now, PageRequest.ofSize(limit))
			.stream()
			.map(NetworkNodeJpaEntity::toDomain)
			.toList();
	}
}
