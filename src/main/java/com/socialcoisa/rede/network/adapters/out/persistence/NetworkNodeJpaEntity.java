package com.socialcoisa.rede.network.adapters.out.persistence;

import java.math.BigDecimal;
import java.time.Instant;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.socialcoisa.rede.network.domain.NetworkNode;
import com.socialcoisa.rede.network.domain.NodeKind;
import com.socialcoisa.rede.network.domain.NodeProfile;
import com.socialcoisa.rede.network.domain.NodeStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "network_nodes")
class NetworkNodeJpaEntity {

	@Id
	@Column(length = 40)
	private String id;

	@Column(name = "display_name", nullable = false, length = 120)
	private String displayName;

	@Column(name = "owner_user_id", nullable = false, length = 40)
	private String ownerUserId;

	@Column(nullable = false, length = 24)
	private String status;

	/** V409: SERVER (padrão dos nós existentes) ou BROWSER (identidade própria de navegador). */
	@Column(name = "node_kind", nullable = false, length = 16)
	private String nodeKind = "SERVER";

	/** Coordenadas JWK da chave pública do dispositivo (só em nó BROWSER). */
	@Column(name = "device_key_x", length = 64)
	private String deviceKeyX;

	@Column(name = "device_key_y", length = 64)
	private String deviceKeyY;

	@Column(name = "device_key_thumbprint", length = 64)
	private String deviceKeyThumbprint;

	/** Limites e consentimentos declarados pelo participante para o próprio navegador. */
	@Column(name = "browser_storage_mb", nullable = false)
	private int browserStorageMb;

	@Column(name = "browser_bandwidth_mbps", nullable = false)
	private int browserBandwidthMbps;

	@Column(name = "browser_processing_enabled", nullable = false)
	private boolean browserProcessingEnabled;

	@Column(name = "browser_storage_enabled", nullable = false)
	private boolean browserStorageEnabled;

	/** JSON objeto de booleanos: o que o navegador declarou suportar (nunca permissão). */
	@Column(name = "browser_capabilities", columnDefinition = "text")
	private String browserCapabilities;

	@Column(nullable = false, length = 255)
	private String profiles;

	/**
	 * O que o nó declarou conseguir executar (V390), em JSON array. {@code null} = não declarou
	 * (runtime anterior); lista vazia não é nula, e o despacho respeita as duas de forma diferente.
	 */
	@Column(name = "executor_task_types", columnDefinition = "text")
	private String executorTaskTypes;

	@Column(name = "declared_cpu_cores", nullable = false)
	private int declaredCpuCores;

	@Column(name = "declared_memory_mb", nullable = false)
	private int declaredMemoryMb;

	@Column(name = "declared_disk_mb", nullable = false)
	private int declaredDiskMb;

	@Column(name = "declared_bandwidth_mbps", nullable = false)
	private int declaredBandwidthMbps;

	@Column(name = "observed_cpu_percent")
	private Double observedCpuPercent;

	@Column(name = "observed_memory_mb")
	private Integer observedMemoryMb;

	/** {@code null} em nó cujo runtime só manda o uso (ou que ainda não bateu coração). */
	@Column(name = "observed_memory_available_mb")
	private Integer observedMemoryAvailableMb;

	@Column(name = "observed_running_tasks")
	private Integer observedRunningTasks;

	@Column(name = "observed_latency_ms")
	private Integer observedLatencyMs;

	@Column(name = "observed_disk_free_mb")
	private Long observedDiskFreeMb;

	@Column(name = "observed_disk_total_mb")
	private Long observedDiskTotalMb;

	/** IOPS medido entre dois heartbeats (brief §8.2); {@code null} = não medido, diferente de 0. */
	@Column(name = "observed_disk_iops")
	private Double observedDiskIops;

	/** Latência média por operação de disco no último intervalo; {@code null} = não medido. */
	@Column(name = "observed_disk_latency_ms")
	private Double observedDiskLatencyMs;

	/**
	 * Maior temperatura entre os sensores da máquina, em graus (brief §8.2); {@code null} = a máquina
	 * não tem sensor legível, que é "não disponível" e não uma temperatura medida.
	 *
	 * <p>Sem o {@code JdbcTypeCode}, o {@link BigDecimal} mapeia para {@code decimal(38,2)} e o
	 * Dialect do MariaDB recusa contra a coluna {@code double} da V382; como {@code double}, ele espera
	 * {@code Types.DOUBLE} — o tipo da coluna nos dois bancos (H2 e MariaDB).</p>
	 */
	@Column(name = "observed_temperature_c")
	@JdbcTypeCode(SqlTypes.DOUBLE)
	private BigDecimal observedTemperatureC;

	@Column(name = "observed_content_used_mb")
	private Long observedContentUsedMb;

	@Column(name = "observed_bytes_in_mb")
	private Long observedBytesInMb;

	@Column(name = "observed_bytes_out_mb")
	private Long observedBytesOutMb;

	@Column(name = "consecutive_failures", nullable = false)
	private int consecutiveFailures;

	@Column(name = "quarantined_until")
	private Instant quarantinedUntil;

	@Column(name = "quarantine_reason", length = 40)
	private String quarantineReason;

	@Column(length = 64)
	private String region;

	@Column(length = 2)
	private String country;

	@Column(name = "runtime_version", length = 32)
	private String runtimeVersion;

	@Column(name = "approved_by", length = 40)
	private String approvedBy;

	@Column(name = "approved_at")
	private Instant approvedAt;

	@Column(name = "revoked_at")
	private Instant revokedAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "last_seen_at")
	private Instant lastSeenAt;

	/**
	 * Endereço de origem do último contato (V350, brief §5). Lido pela borda — o nó atrás de NAT
	 * não informa IP. {@code null} é "não medido".
	 */
	@Column(name = "observed_ip")
	private String observedIp;

	/** Instante da última MUDANÇA de {@code observedIp}; {@code null} enquanto ele não mudou. */
	@Column(name = "observed_ip_changed_at")
	private Instant observedIpChangedAt;

	/** Versão da permissão: 1 no enroll, +1 em cada transição administrativa (V313). */
	@Column(name = "config_version", nullable = false)
	private int configVersion = 1;

	/** Instante em que a permissão vigente passou a valer; null em linha anterior à V313. */
	@Column(name = "config_issued_at")
	private Instant configIssuedAt;

	protected NetworkNodeJpaEntity() {
	}

	NetworkNodeJpaEntity(String id, String displayName, String ownerUserId, String status, String profiles,
			int declaredCpuCores, int declaredMemoryMb, int declaredDiskMb, int declaredBandwidthMbps, String region,
			String country, Instant createdAt) {
		this.id = id;
		this.displayName = displayName;
		this.ownerUserId = ownerUserId;
		this.status = status;
		this.profiles = profiles;
		this.declaredCpuCores = declaredCpuCores;
		this.declaredMemoryMb = declaredMemoryMb;
		this.declaredDiskMb = declaredDiskMb;
		this.declaredBandwidthMbps = declaredBandwidthMbps;
		this.region = region;
		this.country = country;
		this.createdAt = createdAt;
		// O enroll é a primeira permissão do nó: versão 1 já nasce carimbada com o instante em que
		// ele entrou. Sem isso a leitura seguinte teria de inventar um instante, e inventar é o que
		// faz a config parecer nova sem ter mudado.
		this.configVersion = 1;
		this.configIssuedAt = createdAt;
	}

	/**
	 * Nó de navegador (V409): nasce ACTIVE por opt-in explícito do dono + prova de posse, porém
	 * com perfis vazios e tipo BROWSER — nunca é candidato a tarefa de servidor.
	 */
	NetworkNodeJpaEntity(String id, String displayName, String ownerUserId, String status, String profiles,
			String region, String country, Instant createdAt, String nodeKind, String deviceKeyX,
			String deviceKeyY, String deviceKeyThumbprint, int browserStorageMb, int browserBandwidthMbps,
			boolean browserProcessingEnabled, boolean browserStorageEnabled, String browserCapabilities) {
		this(id, displayName, ownerUserId, status, profiles, 0, 0, 0, 0, region, country, createdAt);
		this.nodeKind = nodeKind;
		this.deviceKeyX = deviceKeyX;
		this.deviceKeyY = deviceKeyY;
		this.deviceKeyThumbprint = deviceKeyThumbprint;
		this.browserStorageMb = browserStorageMb;
		this.browserBandwidthMbps = browserBandwidthMbps;
		this.browserProcessingEnabled = browserProcessingEnabled;
		this.browserStorageEnabled = browserStorageEnabled;
		this.browserCapabilities = browserCapabilities;
	}

	NetworkNode toDomain() {
		return new NetworkNode(id, displayName, ownerUserId, NodeStatus.valueOf(status),
			NodeProfilesCsv.parse(profiles), region, country, runtimeVersion, lastSeenAt, declaredCpuCores,
			declaredMemoryMb, declaredDiskMb, declaredBandwidthMbps, observedCpuPercent,
			NetworkNode.usageFrom(observedMemoryMb, observedMemoryAvailableMb, declaredMemoryMb),
			observedMemoryAvailableMb, observedRunningTasks, observedLatencyMs, observedDiskFreeMb,
			observedDiskTotalMb, observedDiskIops, observedDiskLatencyMs, observedContentUsedMb,
			observedBytesInMb, observedBytesOutMb, consecutiveFailures, quarantinedUntil, quarantineReason,
			observedTemperatureC, declaramExecutaveis(executorTaskTypes),
			nodeKind == null ? NodeKind.SERVER : NodeKind.valueOf(nodeKind));
	}

	String id() {
		return id;
	}

	String displayName() {
		return displayName;
	}

	String ownerUserId() {
		return ownerUserId;
	}

	Instant lastSeenAt() {
		return lastSeenAt;
	}

	String nodeKind() {
		return nodeKind;
	}

	String deviceKeyX() {
		return deviceKeyX;
	}

	String deviceKeyY() {
		return deviceKeyY;
	}

	String deviceKeyThumbprint() {
		return deviceKeyThumbprint;
	}

	int browserStorageMb() {
		return browserStorageMb;
	}

	int browserBandwidthMbps() {
		return browserBandwidthMbps;
	}

	boolean browserProcessingEnabled() {
		return browserProcessingEnabled;
	}

	boolean browserStorageEnabled() {
		return browserStorageEnabled;
	}

	String browserCapabilities() {
		return browserCapabilities;
	}

	String runtimeVersion() {
		return runtimeVersion;
	}

	/**
	 * O JSON array da V390 como lista. {@code null} (nunca declarou) continua {@code null}: lista
	 * vazia e "não declarou" têm significados diferentes no despacho, e `List.of()` apagaria a
	 * diferença.
	 */
	private static java.util.List<String> declaramExecutaveis(String json) {
		if (json == null || json.isBlank()) {
			return null;
		}
		String corpo = json.trim();
		if (corpo.startsWith("[") && corpo.endsWith("]")) {
			corpo = corpo.substring(1, corpo.length() - 1);
		}
		return java.util.Arrays.stream(corpo.split(","))
			.map(item -> item.trim().replaceAll("^\"|\"$", ""))
			.filter(item -> !item.isEmpty())
			.toList();
	}

	String status() {
		return status;
	}

	int configVersion() {
		return configVersion;
	}

	Instant configIssuedAt() {
		return configIssuedAt;
	}

	Instant createdAt() {
		return createdAt;
	}

	/** CSV de perfis: o domínio recebe o conjunto, o banco guarda texto. */
	static final class NodeProfilesCsv {

		private NodeProfilesCsv() {
		}

		static String join(java.util.Collection<NodeProfile> profiles) {
			return profiles.stream().map(Enum::name).sorted().collect(java.util.stream.Collectors.joining(","));
		}

		static java.util.Set<NodeProfile> parse(String csv) {
			if (csv == null || csv.isBlank()) {
				return java.util.Set.of();
			}
			return java.util.Arrays.stream(csv.split(","))
				.map(String::trim)
				.filter(item -> !item.isEmpty())
				.map(NodeProfile::valueOf)
				.collect(java.util.stream.Collectors.toUnmodifiableSet());
		}
	}
}
