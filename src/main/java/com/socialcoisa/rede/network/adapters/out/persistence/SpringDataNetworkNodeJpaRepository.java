package com.socialcoisa.rede.network.adapters.out.persistence;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataNetworkNodeJpaRepository extends JpaRepository<NetworkNodeJpaEntity, String> {

	@Query("select n from NetworkNodeJpaEntity n where n.nodeKind = 'SERVER' order by n.createdAt desc")
	List<NetworkNodeJpaEntity> listRecent(PageRequest page);

	@Query("select n from NetworkNodeJpaEntity n where n.ownerUserId = :owner order by n.createdAt desc")
	List<NetworkNodeJpaEntity> listByOwner(@Param("owner") String owner, PageRequest page);

	@Query("select n from NetworkNodeJpaEntity n where n.ownerUserId = :owner and n.nodeKind = :kind "
			+ "order by n.createdAt desc")
	List<NetworkNodeJpaEntity> listByOwnerAndKind(@Param("owner") String owner, @Param("kind") String kind,
			PageRequest page);

	Optional<NetworkNodeJpaEntity> findByDeviceKeyThumbprint(String thumbprint);

	@Query("select n from NetworkNodeJpaEntity n where n.id = :id and n.nodeKind = 'BROWSER'")
	Optional<NetworkNodeJpaEntity> findBrowserById(@Param("id") String id);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.runtimeVersion = :version, n.lastSeenAt = :now "
			+ "where n.id = :id and n.nodeKind = 'BROWSER' and n.status <> 'REVOKED'")
	int touchBrowserHeartbeat(@Param("id") String id, @Param("version") String version, @Param("now") Instant now);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.browserStorageMb = :storageMb, "
			+ "n.browserBandwidthMbps = :bandwidthMbps, n.browserProcessingEnabled = :processingEnabled, "
			+ "n.browserStorageEnabled = :storageEnabled "
			+ "where n.id = :id and n.nodeKind = 'BROWSER' and n.status <> 'REVOKED'")
	int updateBrowserLimits(@Param("id") String id, @Param("storageMb") int storageMb,
			@Param("bandwidthMbps") int bandwidthMbps, @Param("processingEnabled") boolean processingEnabled,
			@Param("storageEnabled") boolean storageEnabled);

	@Query("select count(n) from NetworkNodeJpaEntity n where n.status = :status and n.nodeKind = 'SERVER'")
	long countServerByStatus(@Param("status") String status);

	/** Nós {@code BROWSER} para o painel de moderação, mais novos primeiro. */
	@Query("select n from NetworkNodeJpaEntity n where n.nodeKind = 'BROWSER' order by n.createdAt desc")
	List<NetworkNodeJpaEntity> listBrowser(PageRequest page);

	/** Pares BROWSER ativos e com heartbeat recente (descoberta e sinalização da etapa F). */
	@Query("select n from NetworkNodeJpaEntity n where n.nodeKind = 'BROWSER' and n.status = 'ACTIVE' "
			+ "and n.lastSeenAt > :seenAfter order by n.lastSeenAt desc")
	List<NetworkNodeJpaEntity> listAvailableBrowsers(@Param("seenAfter") Instant seenAfter, PageRequest page);

	/*
	 * Toda transição administrativa soma 1 em `configVersion` e carimba `configIssuedAt`. A versão é
	 * derivada do ciclo de vida dentro do próprio UPDATE: um contador que o chamador incrementasse
	 * dependeria de ele lembrar, e a primeira transição esquecida deixaria o nó aplicando permissão
	 * velha para sempre.
	 */

	/*
	 * clearAutomatically nas transições e nas duas operações de quarentena: o chamador SEMPRE relê o
	 * nó logo depois — o heartbeat devolve o estado, a aprovação devolve a view, o despacho lê a
	 * saúde. Sem limpar, a releitura vem do contexto de persistência e traz a linha ANTERIOR ao
	 * UPDATE: um nó recém-quarentenado continuaria lendo como ACTIVE dentro da mesma transação e
	 * receberia tarefa justamente no ciclo em que o conflito foi detectado.
	 */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.status = :status, n.approvedBy = :actor, n.approvedAt = :now, "
			+ "n.configVersion = n.configVersion + 1, n.configIssuedAt = :now "
			+ "where n.id = :id and n.status <> 'REVOKED'")
	int approve(@Param("id") String id, @Param("status") String status, @Param("actor") String actor,
			@Param("now") Instant now);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.status = :status, n.revokedAt = :now, "
			+ "n.configVersion = n.configVersion + 1, n.configIssuedAt = :now "
			+ "where n.id = :id and n.status <> 'REVOKED'")
	int revoke(@Param("id") String id, @Param("status") String status, @Param("now") Instant now);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.status = :status, n.configVersion = n.configVersion + 1, "
			+ "n.configIssuedAt = :now where n.id = :id and n.status <> 'REVOKED'")
	int changeStatus(@Param("id") String id, @Param("status") String status, @Param("now") Instant now);

	/*
	 * Mudança de contrato (limites declarados + perfis) numa instrução só, com a mesma regra de
	 * versão das transições de status: a config assinada do nó carrega limites e perfis, então um
	 * contrato novo sem versão nova seria permissão nova que o runtime nunca aplicaria. Nó revogado
	 * não recebe contrato novo — é terminal.
	 */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.declaredCpuCores = :cpu, n.declaredMemoryMb = :memory, "
			+ "n.declaredDiskMb = :disk, n.declaredBandwidthMbps = :bandwidth, n.profiles = :profiles, "
			+ "n.configVersion = n.configVersion + 1, n.configIssuedAt = :now "
			+ "where n.id = :id and n.status <> 'REVOKED'")
	int updateContract(@Param("id") String id, @Param("cpu") int cpu, @Param("memory") int memory,
			@Param("disk") int disk, @Param("bandwidth") int bandwidth, @Param("profiles") String profiles,
			@Param("now") Instant now);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.configVersion = n.configVersion + 1, n.configIssuedAt = :now "
			+ "where n.id = :id and n.status <> 'REVOKED'")
	int touchConfig(@Param("id") String id, @Param("now") Instant now);

	/**
	 * Marca o instante da mudança de IP <b>antes</b> de sobrescrever o endereço.
	 *
	 * <p>Duas instruções em vez de um `case when` numa só: a condição "o IP anterior não é nulo e
	 * é diferente do novo" precisa ler a coluna que a outra instrução escreve, e no JPA/JPQL isso
	 * sai como `InvalidDataAccessApiUsageException` em alguns caminhos de flush. Aqui a ordem é
	 * explícita: primeiro decide olhando o valor antigo, depois grava o novo.</p>
	 *
	 * <p>Não marca quando não havia valor: o primeiro contato é conhecimento, não mudança.</p>
	 */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.observedIpChangedAt = :now "
			+ "where n.id = :id and n.observedIp is not null and n.observedIp <> :ip")
	int markIpChanged(@Param("id") String id, @Param("ip") String ip, @Param("now") Instant now);

	/** Grava o endereço de origem visto agora. Separado da marca para a ordem não depender do ORM. */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.observedIp = :ip where n.id = :id")
	int setObservedIp(@Param("id") String id, @Param("ip") String ip);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.executorTaskTypes = :tipos where n.id = :id")
	int setExecutorTaskTypes(@Param("id") String id, @Param("tipos") String tipos);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.runtimeVersion = :version, n.observedCpuPercent = :cpu, "
			+ "n.observedMemoryMb = :memory, n.observedMemoryAvailableMb = :memoryAvailable, "
			+ "n.observedRunningTasks = :tasks, n.observedDiskFreeMb = :diskFree, "
			+ "n.observedDiskTotalMb = :diskTotal, n.observedDiskIops = :diskIops, "
			+ "n.observedDiskLatencyMs = :diskLatency, n.observedTemperatureC = :temperature, "
			+ "n.observedContentUsedMb = :usedMb, "
			+ "n.observedBytesInMb = :bytesIn, n.observedBytesOutMb = :bytesOut, "
			+ "n.lastSeenAt = :now where n.id = :id")
	int heartbeat(@Param("id") String id, @Param("version") String version, @Param("cpu") Double cpu,
			@Param("memory") Integer memory, @Param("memoryAvailable") Integer memoryAvailable,
			@Param("tasks") Integer tasks, @Param("diskFree") Long diskFree,
			@Param("diskTotal") Long diskTotal, @Param("diskIops") Double diskIops,
			@Param("diskLatency") Double diskLatency, @Param("temperature") BigDecimal temperature,
			@Param("usedMb") Long usedMb, @Param("bytesIn") Long bytesIn,
			@Param("bytesOut") Long bytesOut, @Param("now") Instant now);

	@Query("select n from NetworkNodeJpaEntity n where n.status = 'ACTIVE' and n.nodeKind = 'SERVER' "
			+ "and n.lastSeenAt >= :seenAfter order by n.lastSeenAt desc")
	List<NetworkNodeJpaEntity> findCandidates(@Param("seenAfter") Instant seenAfter, PageRequest page);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select n from NetworkNodeJpaEntity n where n.status = 'ACTIVE' and n.nodeKind = 'SERVER' "
			+ "and n.lastSeenAt >= :seenAfter order by n.id asc")
	List<NetworkNodeJpaEntity> findCandidatesForUpdate(@Param("seenAfter") Instant seenAfter, PageRequest page);

	/*
	 * Desfecho de tarefa, em uma instrução só. Concorrência: dois resultados do mesmo nó chegam por
	 * requisições distintas e o streak é lido-modificado-escrito. Um UPDATE relativo (o próprio banco
	 * calcula o próximo valor) evita a leitura seguida de escrita, que perderia uma das duas.
	 *
	 * clearAutomatically: o chamador relê o nó logo depois para decidir a janela de remoção; sem
	 * limpar, a releitura viria do contexto de persistência e traria o streak ANTERIOR, então a
	 * decisão usaria um número que já não existe.
	 */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.consecutiveFailures = case when :success = true then 0 "
			+ "else n.consecutiveFailures + 1 end, "
			+ "n.observedLatencyMs = case when :latency is null then n.observedLatencyMs "
			+ "when n.observedLatencyMs is null then :latency "
			+ "else (n.observedLatencyMs * 3 + :latency) / 4 end "
			+ "where n.id = :id")
	int recordOutcome(@Param("id") String id, @Param("success") boolean success, @Param("latency") Long latency);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.quarantinedUntil = :until, n.quarantineReason = :reason "
			+ "where n.id = :id")
	int quarantine(@Param("id") String id, @Param("reason") String reason, @Param("until") Instant until);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update NetworkNodeJpaEntity n set n.quarantinedUntil = null, n.quarantineReason = null, "
			+ "n.consecutiveFailures = 0 where n.id = :id")
	int release(@Param("id") String id);

	@Query("select n from NetworkNodeJpaEntity n where n.status = 'ACTIVE' and n.nodeKind = 'SERVER' "
			+ "and n.quarantinedUntil is not null and n.quarantinedUntil <= :now order by n.quarantinedUntil asc")
	List<NetworkNodeJpaEntity> findQuarantineExpired(@Param("now") Instant now, PageRequest page);
}
