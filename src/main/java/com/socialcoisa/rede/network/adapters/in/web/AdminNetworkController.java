package com.socialcoisa.rede.network.adapters.in.web;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.network.application.NetworkAlertHistoryService;
import com.socialcoisa.rede.network.application.NetworkDashboardService;
import com.socialcoisa.rede.network.application.ChangeCaptureReadinessService;
import com.socialcoisa.rede.network.application.NetworkNodeService;
import com.socialcoisa.rede.network.application.NodeStorageImpact;
import com.socialcoisa.rede.network.application.StorageHealer;
import com.socialcoisa.rede.network.application.StorageOverviewService;
import com.socialcoisa.rede.network.application.StorageReplicationDispatcher;
import com.socialcoisa.rede.network.application.StorageScrubber;
import com.socialcoisa.rede.network.application.StorageTombstoneCollector;
import com.socialcoisa.rede.network.application.NodeKeyService;
import com.socialcoisa.rede.network.application.port.out.NetworkNodeResponsibleRepository;
import com.socialcoisa.rede.network.application.port.out.NetworkTaskRepository;
import com.socialcoisa.rede.network.application.port.out.NetworkUserDirectory;
import com.socialcoisa.rede.network.application.port.out.NodeKeyRepository;
import com.socialcoisa.rede.network.domain.NetworkNode;
import com.socialcoisa.rede.network.domain.NodeProfile;
import com.socialcoisa.rede.network.domain.NodeStatus;
import com.socialcoisa.rede.shared.audit.AuditTrail;
import com.socialcoisa.rede.shared.web.AdminGuard;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * Administração da rede cooperativa. Tudo aqui é exclusivo do admin: gera o token de
 * provisionamento, emite e revoga a API key de cada nó, aprova, suspende, coloca em quarentena e
 * revoga.
 *
 * <p>Estas rotas ficam sob {@code /admin}, portanto já passam por {@code AdminRouteInterceptor}
 * (trava central) e ainda chamam {@code AdminGuard} aqui, como defesa em profundidade. A API key só
 * aparece em claro na resposta do POST que a gera — as listagens mostram apenas o prefixo.</p>
 */
@RestController
@RequestMapping("/admin/network/nodes")
class AdminNetworkController {

	private final NetworkNodeService nodes;
	private final NodeKeyService keys;
	private final NetworkDashboardService dashboard;
	private final NetworkAlertHistoryService history;
	private final AuditTrail audit;
	private final CurrentUserResolver currentUserResolver;
	private final AdminGuard adminGuard;
	private final StorageScrubber scrubber;
	private final com.socialcoisa.rede.network.application.StorageBalanceReport balance;
	private final StorageOverviewService storageOverview;
	private final StorageHealer healer;
	private final StorageReplicationDispatcher dispatcher;
	private final NetworkNodeResponsibleRepository responsibles;
	private final NetworkUserDirectory users;
	private final com.socialcoisa.rede.network.application.NodeObservabilityService observability;
	private final ChangeCaptureReadinessService changeCapture;
	private final NetworkTaskRepository tasks;
	private final com.socialcoisa.rede.network.application.NetworkTopologyService topology;
	private final StorageTombstoneCollector tombstones;
	private final com.socialcoisa.rede.network.application.NodeUptimeService uptime;
	private final NodeStorageImpact nodeStorageImpact;

	AdminNetworkController(NetworkNodeService nodes, NodeKeyService keys, NetworkDashboardService dashboard,
			AuditTrail audit, CurrentUserResolver currentUserResolver, AdminGuard adminGuard,
			StorageScrubber scrubber,
			com.socialcoisa.rede.network.application.StorageBalanceReport balance,
			NetworkNodeResponsibleRepository responsibles, NetworkUserDirectory users,
			com.socialcoisa.rede.network.application.NodeObservabilityService observability,
			ChangeCaptureReadinessService changeCapture, StorageOverviewService storageOverview,
			StorageHealer healer, StorageReplicationDispatcher dispatcher, NetworkTaskRepository tasks,
			com.socialcoisa.rede.network.application.NetworkTopologyService topology,
			NetworkAlertHistoryService history,
			StorageTombstoneCollector tombstones,
			com.socialcoisa.rede.network.application.NodeUptimeService uptime,
			NodeStorageImpact nodeStorageImpact) {
		this.nodes = nodes;
		this.keys = keys;
		this.dashboard = dashboard;
		this.audit = audit;
		this.currentUserResolver = currentUserResolver;
		this.adminGuard = adminGuard;
		this.scrubber = scrubber;
		this.balance = balance;
		this.responsibles = responsibles;
		this.users = users;
		this.observability = observability;
		this.changeCapture = changeCapture;
		this.storageOverview = storageOverview;
		this.healer = healer;
		this.dispatcher = dispatcher;
		this.tasks = tasks;
		this.topology = topology;
		this.history = history;
		this.tombstones = tombstones;
		this.uptime = uptime;
		this.nodeStorageImpact = nodeStorageImpact;
	}

	/**
	 * O nó como o painel o vê. `keyId`, `keyPrefix` e `keyUsed` vêm da chave vigente: sem eles o
	 * admin não sabe se o nó já tem chave, se ela já foi usada, nem qual revogar. A chave em claro
	 * nunca aparece aqui. A capacidade declarada (`declared*`) também vai: é o valor vigente que a
	 * tela de capacidade edita — sem ele o admin muda de capacidade sem ver o que o participante
	 * cedeu hoje.
	 */
	record NodeView(String id, String displayName, String ownerUserId, String status, List<String> profiles,
			String region, String runtimeVersion, Instant lastSeenAt, boolean operable, String keyId,
			String keyPrefix, boolean keyUsed, Integer latencyMs, int failureStreak, boolean degraded,
			String quarantineReason, Instant quarantinedUntil, int declaredCpuCores, int declaredMemoryMb,
			int declaredDiskMb, int declaredBandwidthMbps, long tasksDone, long tasksFailed,
			Long trafficInMb, Long trafficOutMb, ResponsibleView responsible) {

		/**
		 * Quem ativou a possibilidade de o nó servir e quem responde por ele.
		 *
		 * <p>{@code source} diz de onde veio a informação, e os dois casos não se confundem:
		 * {@code ACCOUNT} é o texto do cadastro de uma conta que JÁ tinha token e ativou antes da
		 * fase 1 (o participation path original, que não tem registro próprio de ativação);
		 * {@code JOIN_REQUEST} é a inscrição aprovada (V324), com nome e e-mail exatamente como a
		 * pessoa escreveu no formulário. Um nó sem nenhum dos dois aparece com {@code source} nulo
		 * e o painel mostra o id da conta dona — nunca uma pessoa inventada.</p>
		 */
		record ResponsibleView(String name, String email, String source) {
		}

		/**
		 * O nó como o painel o vê. {@code degraded} e {@code quarantinedUntil} vêm da saúde medida, que
		 * não é {@code status}: um nó ACTIVE pode estar fora do balanceamento por falha, e sem esses
		 * campos o admin veria "ativo" sem entender por que a fila não anda.
		 *
		 * <p>Motivo de quarentena de STATUS com janela vencida segue visível: a de termo divergente
		 * não sai sozinha, e esconder o motivo depois do prazo de revisão deixaria o painel mostrando
		 * um nó parado sem dizer por quê.</p>
		 */
		static NodeView of(NetworkNode node, NodeKeyRepository.NodeKeyRecord key, Instant now,
				ResponsibleView responsible, long tasksDone, long tasksFailed) {
			boolean quarantined = node.quarantined(now);
			boolean showQuarantine = quarantined
				|| (node.status() == NodeStatus.QUARANTINED && node.quarantineReason() != null);
			return new NodeView(node.id(), node.displayName(), node.ownerUserId(), node.status().name(),
				node.profiles().stream().map(Enum::name).sorted().toList(), node.region(), node.runtimeVersion(),
				node.lastSeenAt(), node.canOperate(), key == null ? null : key.id(),
				key == null ? null : key.keyPrefix(), key != null && key.lastUsedAt() != null,
				node.observedLatencyMs(), node.consecutiveFailures(), showQuarantine || node.slow() || node.failing(),
				showQuarantine ? node.quarantineReason() : null, showQuarantine ? node.quarantinedUntil() : null,
				node.declaredCpuCores(), node.declaredMemoryMb(), node.declaredDiskMb(),
				node.declaredBandwidthMbps(), tasksDone, tasksFailed, node.observedBytesInMb(),
				node.observedBytesOutMb(), responsible);
		}
	}

	record IssueTokenRequest(String displayName, String ownerUserId, List<String> profiles) {
	}

	record IssuedTokenView(String token, Instant expiresAt) {
	}

	record IssuedKeyView(String keyId, String apiKey, String prefix) {
	}

	record StatusRequest(String status) {
	}

	/** Campos ausentes mantêm o valor vigente: o painel envia só o que o admin mudou. */
	record CapacityRequest(Integer cpuCores, Integer memoryMb, Integer diskMb, Integer bandwidthMbps) {
	}

	record ProfilesRequest(List<String> profiles) {
	}

	@GetMapping
	List<NodeView> list(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(defaultValue = "200") int limit) {
		admin(sessionToken);
		List<NetworkNode> found = nodes.list(limit);
		// Uma consulta para as chaves de todos os nós: a tela lista até 200 e abriria 200 consultas.
		Map<String, NodeKeyRepository.NodeKeyRecord> activeKeys = keys.activeKeysFor(
			found.stream().map(NetworkNode::id).toList());
		// Responsáveis e contas em duas consultas: a tela lista até 200 nós e abriria 400.
		Map<String, NetworkNodeResponsibleRepository.Responsible> joined = responsibles
			.byNodeIds(found.stream().map(NetworkNode::id).toList());
		Map<String, NetworkUserDirectory.Account> accounts = users
			.byIds(found.stream().map(NetworkNode::ownerUserId).distinct().toList());
		// A contribuição medida também em duas consultas (concluídas e falhas por nó), pelo mesmo
		// motivo: a tela lista até 200 nós.
		List<String> ids = found.stream().map(NetworkNode::id).toList();
		Map<String, Long> done = tasks.countDoneByNode(ids);
		Map<String, Long> failed = tasks.countFailedByNode(ids);
		Instant now = Instant.now();
		return found.stream()
			.map(node -> NodeView.of(node, activeKeys.get(node.id()), now,
				responsibleOf(node, joined.get(node.id()), accounts.get(node.ownerUserId())),
				done.getOrDefault(node.id(), 0L), failed.getOrDefault(node.id(), 0L)))
			.toList();
	}

	/**
	 * Agregados do topo do painel: a rede em números, calculados sobre a mesma lista que {@code GET
	 * /} devolve linha a linha. A tela não precisa mais contar de cabeça quantos nós estão ativos,
	 * degradados ou em quarentena, nem somar capacidade e médias de CPU/memória.
	 */
	@GetMapping("/dashboard")
	NetworkDashboardService.Dashboard dashboard(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		admin(sessionToken);
		return dashboard.dashboard();
	}

	/**
	 * A topologia como dado para a tela desenhar (brief §8.5): nós por domínio de falha, estado de
	 * cada um e as conexões que o cadastro declara.
	 *
	 * <p>A rota não desenha — posição, cor e interação são decisão de front. Ela também não inventa
	 * aresta entre dois nós: a tarefa não guarda o nó de origem, e o que existe é o vínculo
	 * nó → domínio. Ver {@link com.socialcoisa.rede.network.application.NetworkTopologyService}.</p>
	 */
	/**
	 * O histórico de resolução dos alertas (§8.8): o que o quadro mede agora é o retrato; isto é o
	 * filme — quando começou, quantas vezes voltou e quem fechou (humano, com motivo auditado, ou a
	 * medida que deixou de vê-lo). Ver {@link NetworkAlertHistoryService}.
	 */
	@GetMapping("/alerts-history")
	Map<String, Object> alertHistory(
			@RequestParam(required = false) String subject,
			@RequestParam(defaultValue = "100") int limit,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		admin(sessionToken);
		Instant ultima = history.lastScan();
		Map<String, Object> corpo = new LinkedHashMap<>();
		// Sem varredura, `lastScanAt` nulo e a lista vazia dizem a verdade: ninguém olhou ainda.
		corpo.put("lastScanAt", ultima);
		corpo.put("open", history.open(limit));
		corpo.put("entries", history.history(subject, limit));
		return corpo;
	}

	/**
	 * Fecha um alerta aberto por decisão humana. Exige o motivo — o histórico existe para quem
	 * pergunta depois "por que pararam de olhar para isso?", e "resolvido" sem motivo não responde.
	 */
	@PostMapping("/alerts-history/{key}/resolve")
	Map<String, Object> resolveAlert(@PathVariable String key, @RequestBody(required = false) ResolveBody body,
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		var sessao = admin(sessionToken);
		if (body == null || body.note() == null || body.note().isBlank()) {
			throw new ApiException(400, "ALERT_RESOLUTION_REASON_REQUIRED",
				"Informe o motivo da resolucao: o historico guarda o porque.");
		}
		boolean fechado = history.resolve(key, sessao.id().value(), body.note());
		if (!fechado) {
			throw new ApiException(404, "ALERT_NOT_OPEN",
				"Nenhum alerta aberto com esta chave.");
		}
		return Map.of("key", key, "resolved", true);
	}

	record ResolveBody(String note) {
	}

	@GetMapping("/topology")
	com.socialcoisa.rede.network.application.NetworkTopologyService.Topology topologyView(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		admin(sessionToken);
		return topology.topology();
	}

	/**
	 * O Storage no painel (§8.2 do brief): capacidade declarada, disponível medido, uso medido,
	 * objetos e o estado das cópias. Nada aqui é estimado — ver {@link StorageOverviewService}.
	 */
	@GetMapping("/storage/overview")
	StorageOverviewService.Overview storageOverview(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		admin(sessionToken);
		return storageOverview.overview();
	}

	/**
	 * Healing do Storage (fase 3): a lacuna que o {@code /storage/scrub} aponta vira designação
	 * {@code PENDING_REMOTE} para um nó que o nó destino vai puxar e confirmar. Opção de operador,
	 * nunca agendador: cada designação gera tráfego de corpo. {@code dryRun=true} mostra o que
	 * seria feito sem gravar nada. Ver {@link StorageHealer}.
	 */
	@PostMapping("/storage/heal")
	Object healStorage(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(required = false) String bucket,
			@RequestParam(defaultValue = "100") int maxObjects,
			@RequestParam(name = "dryRun", defaultValue = "false") boolean dryRun,
			// Designar e só designar é o comportamento de antes desta rodada; `dispatch=true` também
			// enfileira o OBJECT_PUT para o nó, que é o que faz a réplica acontecer.
			@RequestParam(name = "dispatch", defaultValue = "false") boolean dispatch) {
		var user = admin(sessionToken);
		var relatorio = healer.heal(user.id().value(), bucket, maxObjects, dryRun);
		if (!dispatch || dryRun) {
			return relatorio;
		}
		// Uma passada por objeto designado. Falha de um não derruba os outros: cada designação já é
		// uma obrigação gravada, e o operador vê qual objeto não teve tarefa.
		var enviadas = new java.util.ArrayList<StorageReplicationDispatcher.Dispatched>();
		var puladas = new java.util.ArrayList<StorageReplicationDispatcher.Skipped>();
		for (String objectId : relatorio.designated().stream().map(StorageHealer.HealedObject::objectId)
			.distinct().toList()) {
			var despacho = dispatcher.dispatch(objectId);
			enviadas.addAll(despacho.dispatched());
			puladas.addAll(despacho.skipped());
		}
		return new StorageHealer.ReportWithDispatch(relatorio, new java.util.ArrayList<Object>(enviadas),
			new java.util.ArrayList<Object>(puladas));
	}

	/**
	 * Enfileira o {@code OBJECT_PUT} para as designações pendentes <b>que já existem</b> — inclusive
	 * as gravadas por um upload anterior, que antes esperavam um nó que soubesse puxá-las sozinho.
	 */
	@PostMapping("/storage/objects/{objectId}/dispatch")
	StorageReplicationDispatcher.Report dispatchReplica(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String objectId) {
		admin(sessionToken);
		return dispatcher.dispatch(objectId);
	}

	/**
	 * Varredura de durabilidade do Storage: objetos {@code STORED} com menos cópias confirmadas que
	 * o pedido. É leitura (não repara nada) e serve para o operador ver a lacuna antes que ela vire
	 * um objeto que só existe num disco. {@code bucket} nulo varre o catálogo inteiro.
	 */
	@GetMapping("/storage/scrub")
	StorageScrubber.Report scrubStorage(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(required = false) String bucket,
			@RequestParam(defaultValue = "1000") int maxObjects,
			// Releitura dos corpos: desligada por padrão porque custa disco de quem contribui. Ligada,
			// confere também se o arquivo ainda tem o sha-256 que o catálogo promete.
			@RequestParam(name = "readBodies", defaultValue = "false") boolean readBodies) {
		admin(sessionToken);
		return scrubber.scan(bucket, maxObjects, readBodies);
	}

	/**
	 * O equilíbrio da distribuição entre os nós de armazenamento (brief §16).
	 *
	 * <p>Responde <b>se</b> vale rebalancear e <b>quem</b> está fora do equilíbrio, comparando a
	 * participação de cada nó nas cópias confirmadas com a participação dele na capacidade pronta
	 * (disco livre medido). Não move nada: mover cópias custa banda de quem participa e é decisão
	 * de janela/prioridade, não efeito colateral de um GET.</p>
	 *
	 * <p>Fica sob {@code /nodes/} porque a classe inteira é mapeada ali — o caminho curto
	 * {@code /admin/network/storage/balance} seria outra classe ou um segundo mapeamento.</p>
	 */
	/**
	 * Coleta de lápides do Storage (brief §14): objetos {@code DELETED} há mais que a janela de
	 * retenção têm as cópias restantes recolhidas. Uma lápide que ainda tem cópia continua contando
	 * na durabilidade e pode ser servida por um caminho que não conhece a remoção.
	 *
	 * <p>{@code dryRun} é o padrão: a primeira coisa a fazer num incidente é ver o que sairia sem
	 * apagar. A operação é ato de operador, não de agendador — igual ao healing e à poda do disco
	 * do nó.</p>
	 */
	@PostMapping("/storage/tombstones/collect")
	StorageTombstoneCollector.Report collectTombstones(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(defaultValue = "true") boolean dryRun) {
		CurrentUser admin = admin(sessionToken);
		var relatorio = tombstones.collect(dryRun);
		// A auditoria da coleta é da operação: quantas lápides, em qual janela. As cópias recolhidas
		// não são auditadas uma a uma — seriam centenas de linhas para dizer o que o relatório diz.
		audit.record(admin.id().value(), "STORAGE_TOMBSTONE_COLLECT_RUN", "storage",
			"{\"dryRun\":" + dryRun + ",\"objects\":" + relatorio.collected().size() + "}");
		return relatorio;
	}

	@GetMapping("/storage/balance")
	com.socialcoisa.rede.network.application.StorageBalanceReport.Report storageBalance(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		admin(sessionToken);
		return balance.report();
	}

	/**
	 * O painel do nó: série recente e console recente, para a página de cada nó mostrar os mesmos
	 * quadros do topo do painel de monitoração dentro dele.
	 *
	 * <p>É leitura e é <b>direta do nó</b> no sentido que a arquitetura permite: o nó empurra a
	 * amostra no heartbeat (ele não abre porta — brief §17) e esta rota devolve a janela curta. A
	 * tela recarrega a cada poucos segundos, o que dá o comportamento ao vivo sem o Control Plane
	 * abrir conexão para a máquina de quem participa.</p>
	 */
	@GetMapping("/{id}/observability")
	com.socialcoisa.rede.network.application.NodeObservabilityService.Panel observability(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestParam(defaultValue = "60") int samples,
			@RequestParam(defaultValue = "200") int logs) {
		admin(sessionToken);
		nodes.require(id); // Nó desconhecido é 404, não quadro vazio.
		return observability.panel(id, samples, logs);
	}

	/**
	 * O banco em que esta aplicação roda está pronto para captura de alterações por binlog?
	 *
	 * <p>É leitura e é o que faltava para a decisão de infraestrutura do doc 11 §4: mede
	 * {@code @@log_bin} e {@code @@binlog_format} no servidor real, em vez de afirmar "precisa ligar
	 * binlog" no documento. Não lê o binlog — um leitor exige usuário de replicação e posição
	 * persistente, e existir sem essas condições seria um mecanismo que perde eventos em silêncio.</p>
	 */
	@GetMapping("/change-capture")
	ChangeCaptureReadinessService.Readiness changeCapture(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		admin(sessionToken);
		return changeCapture.check();
	}

	@GetMapping("/{id}")
	NodeView byId(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id) {
		admin(sessionToken);
		return view(nodes.require(id));
	}

	/**
	 * O disco deste nó para a <b>página individual</b> (brief §17): "espaço disponibilizado",
	 * "espaço utilizado" e "espaço disponível".
	 *
	 * <p>Antes isso só existia no painel geral (`/storage/overview` → {@code disks[]}), onde o admin
	 * tinha de procurar a linha do nó. A conta é a <b>mesma</b>: vem do mesmo método que monta a
	 * linha daquele painel, para as duas telas não mostrarem números diferentes do mesmo disco.</p>
	 *
	 * <p>{@code null} (corpo vazio) quando o nó não guarda objeto: chamar de disco de armazenamento
	 * o de um nó de processamento prometeria espaço que ele não oferece. Nó desconhecido é 404, como
	 * em {@code GET /{id}}.</p>
	 */
	@GetMapping("/{id}/storage")
	Object storage(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id) {
		admin(sessionToken);
		nodes.require(id);
		var disco = storageOverview.diskOf(id);
		return disco == null ? java.util.Map.of() : disco;
	}

	/**
	 * A disponibilidade histórica deste nó (brief §7, V369): por dia, quanto esteve no ar e sobre
	 * quanto tempo houve medida.
	 *
	 * <p>Antes este item era "não entregue": a rede registrava transições na trilha, não uma série, e
	 * não havia como responder "ficou no ar 99,2% dos últimos 7 dias". A janela vai de 1 a 90 dias,
	 * com sete por padrão — a mesma janela que o participante vê, para admin e participante não
	 * lerem números diferentes do mesmo nó.</p>
	 */
	@GetMapping("/{id}/uptime")
	com.socialcoisa.rede.network.domain.NodeAvailability uptime(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestParam(defaultValue = "7") int days) {
		admin(sessionToken);
		return uptime.last(nodes.require(id), days);
	}

	/** Token de uso único que cria o nó; não é a chave de operação (ADR-003). */
	@PostMapping("/provision-token")
	IssuedTokenView issueToken(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestBody(required = false) IssueTokenRequest request) {
		CurrentUser admin = admin(sessionToken);
		var profiles = request == null ? List.<String>of() : request.profiles();
		var issued = nodes.issueToken(admin.id().value(), request == null ? null : request.displayName(),
			request == null ? null : request.ownerUserId(), parseProfiles(profiles));
		return new IssuedTokenView(issued.token(), issued.expiresAt());
	}

	/** Gera a API key DESTE nó. A chave em claro aparece só nesta resposta. */
	@PostMapping("/{id}/keys")
	IssuedKeyView issueKey(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id) {
		CurrentUser admin = admin(sessionToken);
		var issued = keys.issue(id, admin.id().value());
		return new IssuedKeyView(issued.keyId(), issued.plainTextKey(), issued.prefix());
	}

	@PostMapping("/{id}/keys/{keyId}/revoke")
	NodeView revokeKey(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @PathVariable String keyId) {
		CurrentUser admin = admin(sessionToken);
		keys.revoke(id, keyId, admin.id().value());
		return view(nodes.require(id));
	}

	@PostMapping("/{id}/approve")
	NodeView approve(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id) {
		CurrentUser admin = admin(sessionToken);
		return view(nodes.approve(id, admin.id().value()));
	}

	@PostMapping("/{id}/status")
	NodeView status(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestBody(required = false) StatusRequest request) {
		CurrentUser admin = admin(sessionToken);
		if (request == null || request.status() == null) {
			throw new ApiException(400, "NODE_STATUS_REQUIRED", "Informe o status.");
		}
		NodeStatus next;
		try {
			next = NodeStatus.valueOf(request.status().trim().toUpperCase(java.util.Locale.ROOT));
		}
		catch (IllegalArgumentException unknown) {
			throw new ApiException(400, "NODE_STATUS_INVALID", "Status desconhecido.");
		}
		return view(nodes.transitions(id, next, admin.id().value()));
	}

	/**
	 * O que a revogação deste nó leva junto (brief §17, "remover nó da rede").
	 *
	 * <p>Leitura, sem efeito. Lista os objetos cuja <b>última</b> cópia de nó está neste nó: revogado,
	 * eles ficam só com a réplica 0 — o disco do Control Plane — e a varredura seguinte os aponta em
	 * {@code onRevokedNode}, para o healing repor. A ordem que o painel deve sugerir é ler aqui,
	 * repor o que importa, e só então revogar.</p>
	 *
	 * <p>{@code planned} é o status pretendido (padrão {@code REVOKED}); {@code warning} só é
	 * verdadeiro quando a revogação aconteceria de fato (nó ainda não revogado) e há objeto a
	 * perder.</p>
	 */
	@GetMapping("/{id}/removal-impact")
	NodeStorageImpact.Impact removalImpact(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestParam(name = "planned", defaultValue = "REVOKED") String planned) {
		admin(sessionToken);
		NodeStatus pretendido;
		try {
			pretendido = NodeStatus.valueOf(planned.trim().toUpperCase(java.util.Locale.ROOT));
		}
		catch (IllegalArgumentException unknown) {
			throw new ApiException(400, "NODE_STATUS_INVALID", "Status desconhecido.");
		}
		return nodeStorageImpact.impact(id, pretendido);
	}

	/** Redefine o que o participante cede (campo ausente = mantém). Mudança de permissão: compõe versão. */
	@PostMapping("/{id}/capacity")
	NodeView capacity(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestBody(required = false) CapacityRequest request) {
		CurrentUser admin = admin(sessionToken);
		if (request == null) {
			throw new ApiException(400, "NODE_CAPACITY_REQUIRED", "Informe a capacidade.");
		}
		return view(nodes.capacity(id, request.cpuCores(), request.memoryMb(), request.diskMb(),
			request.bandwidthMbps(), admin.id().value()));
	}

	/** Redefine os perfis autorizados (lista vazia = nó sem tarefa, sem precisar suspendê-lo). */
	@PostMapping("/{id}/profiles")
	NodeView profiles(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestBody(required = false) ProfilesRequest request) {
		CurrentUser admin = admin(sessionToken);
		List<NodeProfile> next = parseProfilesOptional(request == null ? null : request.profiles());
		return view(nodes.profiles(id, next, admin.id().value()));
	}

	/**
	 * O histórico administrativo do nó: a trilha de auditoria que cada ação desta tela já grava,
	 * lida de volta mais nova primeiro. A página por nó mostra "histórico" sem uma tabela própria —
	 * a trilha que prova as ações é a mesma que as conta.
	 */
	@GetMapping("/{id}/history")
	List<AuditRecordView> history(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestParam(defaultValue = "50") int limit) {
		admin(sessionToken);
		nodes.require(id); // Nó desconhecido é 404, não histórico vazio.
		int capped = Math.min(Math.max(limit, 1), 200);
		return audit.recentForTarget(id, capped).stream()
			.map(record -> new AuditRecordView(record.id(), record.actorId(), record.action(), record.metadata(),
				record.createdAt()))
			.toList();
	}

	record AuditRecordView(String id, String actorId, String action, String metadata, Instant createdAt) {
	}

	/** Um nó com a chave vigente dele: a tela precisa dos dois para desenhar a linha. */
	private NodeView view(NetworkNode node) {
		return NodeView.of(node, keys.activeKeyFor(node.id()), Instant.now(), responsibleOf(node,
			responsibles.find(node.id()).orElse(null), users.byId(node.ownerUserId()).orElse(null)),
			tasks.countDoneByNode(List.of(node.id())).getOrDefault(node.id(), 0L),
			tasks.countFailedByNode(List.of(node.id())).getOrDefault(node.id(), 0L));
	}

	/**
	 * A inscrição manda: quem pediu por escrito responde pela máquina. A conta é o segundo caminho,
	 * e só quando ela existe — um nó provisionado por token administrativo tem conta dona e nome de
	 * conta, e é isso que o painel mostra. Sem nenhum dos dois, {@code null}.
	 */
	private static NodeView.ResponsibleView responsibleOf(NetworkNode node,
			NetworkNodeResponsibleRepository.Responsible joined, NetworkUserDirectory.Account account) {
		if (joined != null) {
			return new NodeView.ResponsibleView(joined.fullName(), joined.email(), joined.source());
		}
		if (account != null) {
			return new NodeView.ResponsibleView(account.name(), account.email(), "ACCOUNT");
		}
		return null;
	}

	private CurrentUser admin(String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(user);
		return user;
	}

	private static List<NodeProfile> parseProfiles(List<String> raw) {
		if (raw == null || raw.isEmpty()) {
			throw new ApiException(400, "NODE_PROFILES_REQUIRED", "Escolha ao menos um perfil.");
		}
		return parseProfilesOptional(raw);
	}

	/** Aqui lista vazia é legítima (tirar tarefa do nó); só nomes desconhecidos recusam. */
	private static List<NodeProfile> parseProfilesOptional(List<String> raw) {
		if (raw == null) {
			return List.of();
		}
		try {
			return raw.stream()
				.filter(item -> item != null && !item.isBlank())
				.map(item -> NodeProfile.valueOf(item.trim().toUpperCase(java.util.Locale.ROOT)))
				.distinct()
				.toList();
		}
		catch (IllegalArgumentException unknown) {
			throw new ApiException(400, "NODE_PROFILES_INVALID", "Perfil de no desconhecido.");
		}
	}
}
