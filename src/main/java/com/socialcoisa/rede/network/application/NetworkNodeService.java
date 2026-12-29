package com.socialcoisa.rede.network.application;

import java.time.Clock;
import java.time.Duration;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.network.application.port.out.NetworkAuthorityRepository;
import com.socialcoisa.rede.network.application.port.out.NetworkNodeRepository;
import com.socialcoisa.rede.network.application.port.out.ProvisionTokenRepository;
import com.socialcoisa.rede.network.domain.NetworkNode;
import com.socialcoisa.rede.network.domain.NodeProfile;
import com.socialcoisa.rede.network.domain.NodeStatus;
import com.socialcoisa.rede.network.domain.StorageNodeKind;
import com.socialcoisa.rede.shared.audit.AuditTrail;
import com.socialcoisa.rede.shared.security.Hashes;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Ciclo de vida dos nós da rede cooperativa: provisionamento, enroll, heartbeat, aprovação,
 * suspensão, quarentena e revogação.
 *
 * <p>Nenhum nó entra sozinho: o token de provisionamento é emitido por um admin, e o nó nasce em
 * PENDING_APPROVAL. Toda transição administrativa grava auditoria.</p>
 */
@Service
public class NetworkNodeService {

	/** TTL padrão do token de provisionamento (ADR-003): curto porque trafega por canal humano. */
	private static final Duration DEFAULT_TOKEN_TTL = Duration.ofMinutes(30);
	private static final int MAX_DISPLAY_NAME = 120;
	private static final int MAX_LIST = 200;

	/**
	 * Tokens vivos por conta na solicitação de auto-serviço. O token é de uso único e curto (30 min
	 * por padrão), mas um loop de cliente abriria linhas até o fim do TTL; três em aberto cobre
	 * "um servidor por perfil" com folga e ainda freia abuso.
	 */
	private static final int MAX_ALIVE_TOKENS_PER_OWNER = 3;

	/** Janela de "vivo": o mesmo corte que o scheduler usa para decidir se manda tarefa. */
	private final Duration staleAfter;

	/** Motivo de quarentena para nó que reportou termo maior que o da autoridade vigente. */
	static final String TERM_CONFLICT = "TERM_CONFLICT";

	private final NetworkNodeRepository nodes;
	private final NetworkAuthorityRepository authorities;
	private final ProvisionTokenRepository tokens;
	private final NodeKeyService keyService;
	private final AuditTrail audit;
	private final Clock clock;
	private final Duration tokenTtl;
	private final Duration conflictWindow;
	/**
	 * Quem responde pelo nó, quando não há conta do site. Fica aqui, e não no serviço de inscrição,
	 * porque o enroll é o único momento em que o nó passa a existir e o dono é decidido.
	 */
	private final com.socialcoisa.rede.network.application.port.out.NetworkNodeResponsibleRepository responsibles;
	private final com.socialcoisa.rede.network.application.port.out.NodeStorageBandwidthRepository storageBandwidth;
	/**
	 * Revogação do certificado mTLS junto com a chave (brief §10).
	 *
	 * <p>{@code @Nullable} porque este serviço também roda em contextos que não criam o de
	 * certificado. Sem o laço, revogar o nó matava a API key e deixava o certificado vigente — e o
	 * handshake aceitaria de volta o nó derrubado. O {@code accepts()} também confere o estado, então
	 * há duas barreiras; esta existe para o banco não contar uma história que a rede não vive.</p>
	 */
	private final com.socialcoisa.rede.network.application.NodeCertificateService certificates;

	/**
	 * O contador diário de disponibilidade (V369). {@code @Nullable} pelo mesmo motivo do
	 * certificado: quem monta o serviço à mão nos testes de ciclo de vida não está contando
	 * disponibilidade.
	 */
	private final NodeUptimeService uptime;

	/**
	 * Forma anterior, sem o serviço de certificado. Existe para quem monta o serviço à mão (testes de
	 * unidade do ciclo de vida) não precisar de um certificado que não está testando.
	 */
	NetworkNodeService(NetworkNodeRepository nodes, NetworkAuthorityRepository authorities,
			ProvisionTokenRepository tokens, NodeKeyService keyService, AuditTrail audit, Clock clock,
			long tokenTtlMinutes, long conflictSeconds, long staleSeconds,
			com.socialcoisa.rede.network.application.port.out.NetworkNodeResponsibleRepository responsibles,
			com.socialcoisa.rede.network.application.port.out.NodeStorageBandwidthRepository storageBandwidth) {
		this(nodes, authorities, tokens, keyService, audit, clock, tokenTtlMinutes, conflictSeconds, staleSeconds,
			responsibles, storageBandwidth, null, null);
	}

	@org.springframework.beans.factory.annotation.Autowired
	NetworkNodeService(NetworkNodeRepository nodes, NetworkAuthorityRepository authorities,
			ProvisionTokenRepository tokens, NodeKeyService keyService, AuditTrail audit, Clock clock,
			@Value("${rede.network.provision-token-ttl-minutes:30}") long tokenTtlMinutes,
			@Value("${rede.network.authority.conflict-quarantine-seconds:600}") long conflictSeconds,
			// Mesma janela de "vivo" do scheduler, do painel e da série: uma janela só, para que um
			// nó não esteja "conectado" num quadro e "fora" no outro.
			@Value("${rede.network.node-stale-seconds:180}") long staleSeconds,
			com.socialcoisa.rede.network.application.port.out.NetworkNodeResponsibleRepository responsibles,
			com.socialcoisa.rede.network.application.port.out.NodeStorageBandwidthRepository storageBandwidth,
			@org.springframework.lang.Nullable
			com.socialcoisa.rede.network.application.NodeCertificateService certificates,
			@org.springframework.lang.Nullable NodeUptimeService uptime) {
		this.nodes = nodes;
		this.authorities = authorities;
		this.tokens = tokens;
		this.keyService = keyService;
		this.audit = audit;
		this.clock = clock;
		this.tokenTtl = tokenTtlMinutes > 0 ? Duration.ofMinutes(tokenTtlMinutes) : DEFAULT_TOKEN_TTL;
		this.conflictWindow = Duration.ofSeconds(Math.max(30, conflictSeconds));
		this.staleAfter = Duration.ofSeconds(Math.max(30, staleSeconds));
		this.responsibles = responsibles;
		this.storageBandwidth = storageBandwidth;
		this.certificates = certificates;
		this.uptime = uptime;
	}

	/**
	 * Emite o token de provisão (uso único). Ele **cria** o nó; a chave de API, que opera o nó, é
	 * emitida depois do enroll — credenciais com ciclos de vida diferentes não podem ser a mesma.
	 */
	@Transactional
	public IssuedToken issueToken(String actorId, String displayName, String ownerUserId,
			List<NodeProfile> profiles) {
		if (displayName == null || displayName.isBlank() || displayName.length() > MAX_DISPLAY_NAME) {
			throw new ApiException(400, "NODE_NAME_INVALID", "Nome do no ausente ou longo demais.");
		}
		if (ownerUserId == null || ownerUserId.isBlank()) {
			throw new ApiException(400, "NODE_OWNER_REQUIRED", "Informe a conta responsavel pelo no.");
		}
		if (profiles == null || profiles.isEmpty()) {
			throw new ApiException(400, "NODE_PROFILES_REQUIRED", "Escolha ao menos um perfil.");
		}
		String plain = NodeIds.next("npt");
		Instant now = clock.instant();
		tokens.insert(Hashes.sha256Hex(plain), displayName.trim(), ownerUserId.trim(),
			profiles.stream().map(Enum::name).sorted().collect(java.util.stream.Collectors.joining(",")),
			now.plus(tokenTtl), actorId, now);
		audit.record(actorId, "NODE_PROVISION_TOKEN_ISSUED", displayName.trim(),
			"{\"owner\":\"" + ownerUserId.trim() + "\"}");
		return new IssuedToken(plain, now.plus(tokenTtl));
	}

	/**
	 * Token de provisionamento emitido na <b>exibição</b> do link de uma inscrição aprovada, não na
	 * aprovação. O serviço de inscrição já consumiu o link e verifica a si mesmo; aqui o token é
	 * criado com o nome e o e-mail de quem pediu, para que o enroll registre o responsável.
	 */
	@Transactional
	public IssuedToken issueForApplicant(String actorId, String displayName, String ownerUserId,
			List<NodeProfile> profiles, String ownerName, String ownerEmail) {
		if (displayName == null || displayName.isBlank() || displayName.length() > MAX_DISPLAY_NAME) {
			throw new ApiException(400, "NODE_NAME_INVALID", "Nome do no ausente ou longo demais.");
		}
		if (profiles == null || profiles.isEmpty()) {
			throw new ApiException(400, "NODE_PROFILES_REQUIRED", "Escolha ao menos um perfil.");
		}
		String plain = NodeIds.next("npt");
		Instant now = clock.instant();
		tokens.insertForApplicant(Hashes.sha256Hex(plain), displayName.trim(), ownerUserId,
			profiles.stream().map(Enum::name).sorted().collect(java.util.stream.Collectors.joining(",")),
			now.plus(tokenTtl), actorId, now, ownerName, ownerEmail);
		return new IssuedToken(plain, now.plus(tokenTtl));
	}

	/**
	 * Solicitação de ingresso pelo próprio participante (interface do participante, ADR-003): o
	 * dono do token é SEMPRE a conta da sessão — o corpo do pedido não escolhe dono, senão a rota
	 * de auto-serviço emitiria credencial para conta alheia. Perfis também não: o participante
	 * declara o servidor; os perfis autorizados são negociados com o admin (que aprova o nó e
	 * emite a chave). A auditoria distingue a origem: NODE_JOIN_REQUESTED, com quem pediu.
	 */
	@Transactional
	public IssuedToken requestJoin(String ownerUserId, String displayName) {
		if (tokens.countAliveForOwner(ownerUserId, clock.instant()) >= MAX_ALIVE_TOKENS_PER_OWNER) {
			throw new ApiException(429, "NODE_JOIN_LIMIT",
				"Voce ja tem solicitacoes de ingresso em aberto: aguarde a aprovacao ou o vencimento.");
		}
		if (displayName == null || displayName.isBlank() || displayName.length() > MAX_DISPLAY_NAME) {
			throw new ApiException(400, "NODE_NAME_INVALID", "Nome do no ausente ou longo demais.");
		}
		String plain = NodeIds.next("npt");
		Instant now = clock.instant();
		tokens.insert(Hashes.sha256Hex(plain), displayName.trim(), ownerUserId, "", now.plus(tokenTtl), ownerUserId,
			now);
		audit.record(ownerUserId, "NODE_JOIN_REQUESTED", displayName.trim(), "{\"owner\":\"" + ownerUserId + "\"}");
		return new IssuedToken(plain, now.plus(tokenTtl));
	}

	/**
	 * Consome o token e cria o nó. Devolve o nó em PENDING_APPROVAL — sem chave ainda: a chave é
	 * emitida pelo fluxo administrativo e o nó só opera depois da aprovação.
	 */
	@Transactional
	public NetworkNode enroll(EnrollCommand command) {
		if (command == null || command.provisionToken() == null || command.provisionToken().isBlank()) {
			throw new ApiException(400, "NODE_TOKEN_INVALID", "Token de provisionamento ausente.");
		}
		String hash = Hashes.sha256Hex(command.provisionToken().trim());
		ProvisionTokenRepository.ProvisionTokenRecord token = tokens.findByHash(hash)
			.orElseThrow(() -> new ApiException(400, "NODE_TOKEN_INVALID", "Token de provisionamento invalido."));
		Instant now = clock.instant();
		if (token.usedAt() != null) {
			throw new ApiException(409, "NODE_TOKEN_USED", "Token de provisionamento ja utilizado.");
		}
		if (!token.expiresAt().isAfter(now)) {
			throw new ApiException(400, "NODE_TOKEN_EXPIRED", "Token de provisionamento expirado.");
		}
		// Consome ANTES de criar: duas requisições concorrentes com o mesmo token não podem gerar
		// dois nós. Quem perde a corrida recebe o 409 do uso único.
		if (!tokens.markUsed(hash, now)) {
			throw new ApiException(409, "NODE_TOKEN_USED", "Token de provisionamento ja utilizado.");
		}
		String nodeId = NodeIds.next("nd");
		nodes.create(nodeId, token.displayName(), token.ownerUserId(), List.copyOf(parseProfiles(token.profiles())),
			command.region(), command.country(), command.cpuCores(), command.memoryMb(), command.diskMb(),
			command.bandwidthMbps(), now);
		// O nó nasce com quem pediu por escrito: a chave veio de um token sem dono (`system-join`) e
		// sem esta linha o painel não teria como dizer quem responde pela máquina. O e-mail casado com
		// uma conta do site já deu dono ao token; a linha de responsável fica como retrato da inscrição.
		if (token.ownerName() != null && token.ownerEmail() != null) {
			responsibles.save(nodeId, token.ownerName(), token.ownerEmail(), "JOIN_REQUEST", now);
		}
		audit.record(token.ownerUserId(), "NODE_ENROLLED", nodeId, "{}");
		return nodes.findById(nodeId)
			.orElseThrow(() -> new IllegalStateException("No recem-criado nao encontrado: " + nodeId));
	}

	@Transactional(readOnly = true)
	public NetworkNode require(String nodeId) {
		return nodes.findById(nodeId)
			.orElseThrow(() -> new ApiException(404, "NODE_UNKNOWN", "No nao encontrado."));
	}

	@Transactional(readOnly = true)
	public List<NetworkNode> list(int limit) {
		return nodes.list(Math.min(Math.max(limit, 1), MAX_LIST));
	}

	@Transactional
	public NetworkNode heartbeat(NetworkNode authenticated, HeartbeatCommand beat) {
		// QUARANTINED por TERM_CONFLICT continua batendo coração: é pelo heartbeat que ele reporta
		// o termo que viu — 403 aqui fecharia o único canal de onde o conflito é detectado. Os
		// outros status não-operáveis seguem barrados como antes, inclusive quarentena manual.
		if (!termConflictQuarantined(authenticated)) {
			requireOperable(authenticated);
		}
		Instant now = clock.instant();
		// Antes de tocar: o heartbeat é a única oportunidade de ver a VOLTA do nó (brief §8.6,
		// histórico de conexão). `lastSeenAt` antigo diz que houve uma janela sem contato; sem este
		// registro, o painel mostra "conectado agora" e não conta que a máquina ficou fora.
		registrarReconexao(authenticated, now);
		// Disponibilidade por dia (V369): o mesmo heartbeat que prova que o nó está vivo alimenta o
		// contador. Fica ao lado da reconexão de propósito — as duas leem o contato anterior, e uma
		// tela não pode dizer que ele ficou fora um tempo que a outra não vê.
		if (uptime != null) {
			uptime.record(authenticated, authenticated.lastSeenAt(), now);
		}
		// O IP de origem vem do transporte, não do corpo: o nó atrás de NAT (brief §5) não informa
		// endereço, e um campo no corpo seria o nó afirmando o próprio endereço — o oposto de medir.
		if (beat.observedIp() != null && !beat.observedIp().isBlank()) {
			nodes.observeIp(authenticated.id(), beat.observedIp(), now);
		}
		// A memória tem duas medidas e uma coluna de uso. `memoryMb` é uso desde a V381; runtime anterior
		// manda só o disponível e o uso é derivado do teto cedido, aqui — antes de gravar, para que o
		// banco nunca guarde "disponível" na coluna de "uso" (era o que fazia: 7900 MB livres viravam
		// "7900 em uso" e o nó saía do balanceamento com a máquina ociosa). A mesma derivação vive em
		// `NetworkNode.usageFrom`, para valer também para quem lê o nó já gravado.
		Integer uso = beat.memoryMb();
		Integer disponivel = beat.memoryAvailableMb();
		if (disponivel == null && uso != null && uso == 0) {
			// Runtime antigo com `/proc/meminfo` ilegível: zero não é disponível possível, e derivar
			// diria "tudo em uso" sobre uma leitura que falhou.
			uso = null;
		}
		if (disponivel == null && uso != null) {
			disponivel = uso;
			uso = NetworkNode.usageFrom(null, disponivel, authenticated.declaredMemoryMb());
		}
		// O disco segue a mesma régua da memória: medida fisicamente impossível não vira medida. O
		// runtime do ciclo 158 já bloqueia retrocesso de contador e não manda negativo, mas a rota
		// não pode depender do medidor para isso — um corpo forjado com a chave do nó, um runtime
		// divergente ou uma reescrita futura do `awk` passariam IOPS -42,5 e latência -1,0 ms para
		// o quadro e para a série, que é pior que não medir.
		Double iops = naoNegativo(beat.diskIops());
		Double latencia = naoNegativo(beat.diskLatencyMs());
		nodes.touch(authenticated.id(), beat.runtimeVersion(), beat.cpuPercent(), uso, disponivel,
			beat.runningTasks(), beat.diskFreeMb(), beat.diskTotalMb(), iops, latencia,
			beat.temperatureC(), beat.contentUsedMb(), beat.bytesInMb(), beat.bytesOutMb(), now);
		NetworkNode updated = require(authenticated.id());
		quarantineOnTermConflict(updated, beat.observedTerm(), now);
		return require(authenticated.id());
	}

	/**
	 * O que o nó declarou conseguir EXECUTAR (brief §8.2, "Health checks").
	 *
	 * <p>A permissão assinada autoriza por perfil; isto é a capacidade da máquina, que o Control
	 * Plane não vê de fora (ele nunca abre conexão para o nó). A declaração é do nó e só pode
	 * escolher entre os tipos que a config dele autoriza: um tipo fora dela não entra na lista —
	 * declarar capacidade de algo que não pode executar não muda nada, e guardar isso deixaria o
	 * painel dizendo que o nó sabe fazer o que o Control Plane nunca lhe pediria.</p>
	 */
	@Transactional
	public NetworkNode declareExecutorCapabilities(NetworkNode authenticated, java.util.List<String> declarados) {
		requireOperable(authenticated);
		java.util.List<String> autorizados = NetworkConfigService.allowedTasks(authenticated);
		java.util.List<String> validos = declarados == null ? java.util.List.of()
			: declarados.stream().filter(tipo -> tipo != null && autorizados.contains(tipo))
				.distinct()
				.sorted()
				.toList();
		nodes.observeExecutorTaskTypes(authenticated.id(), validos, clock.instant());
		return require(authenticated.id());
	}

	/** Medida que não pode existir (negativa ou não numérica) é "não medido", nunca um número. */
	private static Double naoNegativo(Double value) {
		return value == null || value.isNaN() || value.isInfinite() || value < 0 ? null : value;
	}

	/**
	 * Registra a volta de um nó que estava fora da janela de "vivo".
	 *
	 * <p>É o histórico de conexão do brief §8.6. Não é log de cada heartbeat — seria uma linha por
	 * ciclo por nó e afogaria a trilha; é a <b>transição</b>: o nó esteve fora por quanto tempo e
	 * voltou quando. O intervalo fica em {@code offlineForSeconds}, calculado a partir do último
	 * contato que o Control Plane tinha.</p>
	 *
	 * <p>Nó que nunca bateu coração não é "reconexão": é o primeiro contato, e registrá-lo como
	 * volta sombreada um incidente que não houve.</p>
	 */
	private void registrarReconexao(NetworkNode node, Instant now) {
		Instant anterior = node.lastSeenAt();
		if (anterior == null || anterior.isAfter(now.minus(staleAfter))) {
			return;
		}
		long fora = Math.max(0, Duration.between(anterior, now).getSeconds());
		audit.record(node.id(), "NETWORK_NODE_RECONNECTED", node.id(),
			"{\"offlineForSeconds\":" + fora + ",\"lastSeenAt\":\"" + anterior + "\"}");
	}

	/**
	 * Regra 5 da contingência (06-contingencia.md §4): nó que reporta termo MAIOR que o da
	 * autoridade vigente viu um controlador que este Control Plane não conhece — há dois mandos.
	 * O nó entra em {@code QUARANTINED} e para de receber tarefa na hora. Termo igual ou menor é
	 * normal: menor o próprio nó já recusa (term_regressao), e quem está atrasado não é culpado.
	 *
	 * <p>A quarentena de status não é liberada por relógio — o {@code findQuarantineExpired} só
	 * escolhe nós {@code ACTIVE} —, porque divergência de termo não se resolve esperando: só
	 * decisão humana (investigar qual controlador está errado) reativa o nó. A janela gravada em
	 * {@code quarantinedUntil} é só o horizonte de revisão que aparece no painel.</p>
	 */
	private static boolean termConflictQuarantined(NetworkNode node) {
		return node.status() == NodeStatus.QUARANTINED && TERM_CONFLICT.equals(node.quarantineReason());
	}

	private void quarantineOnTermConflict(NetworkNode node, Integer observedTerm, Instant now) {
		if (observedTerm == null || node.status() == NodeStatus.QUARANTINED) {
			return;
		}
		if (node.status() != NodeStatus.ACTIVE) {
			// Só nó operante pode entrar em conflito de termo: um PENDING_APPROVAL não tem tarefa a
			// perder, e trocar o status dele por QUARANTINED apagaria a fila de aprovação humana.
			return;
		}
		NetworkAuthorityRepository.AuthorityRecord current = authorities.current().orElse(null);
		if (current == null || observedTerm <= current.term()) {
			return;
		}
		Instant reviewBy = now.plus(conflictWindow);
		// changeStatus bumpa configVersion: a config assinada que o nó busca na próxima leva o
		// termo vigente, e o runtime dele para de operar com termo que ele mesmo viu ser maior.
		nodes.updateStatus(node.id(), NodeStatus.QUARANTINED, "system", now);
		nodes.quarantine(node.id(), TERM_CONFLICT, reviewBy);
		audit.record("system", "NETWORK_NODE_QUARANTINED", node.id(), "{\"reason\":\"" + TERM_CONFLICT
			+ "\",\"observedTerm\":" + observedTerm + ",\"authorityTerm\":" + current.term()
			+ ",\"reviewBy\":\"" + reviewBy + "\"}");
	}

	@Transactional
	public NetworkNode approve(String nodeId, String actorId) {
		NetworkNode node = require(nodeId);
		if (node.status() == NodeStatus.REVOKED) {
			throw new ApiException(409, "NODE_REVOKED", "No revogado nao volta: cadastre outro.");
		}
		nodes.updateStatus(nodeId, NodeStatus.ACTIVE, actorId, clock.instant());
		// Divergência de termo não expira por relógio: o único caminho de volta é decisão humana, e
		// é esta reaprovação. Sem limpar a janela, o nó ficaria ACTIVE e ainda assim fora do
		// balanceamento — liberado no papel, inútil na prática. A quarentena de saúde não é tocada
		// aqui: ela tem o próprio relógio e quem a encerra é o worker.
		if (TERM_CONFLICT.equals(node.quarantineReason())) {
			nodes.release(nodeId);
		}
		audit.record(actorId, "NODE_APPROVED", nodeId, "{}");
		return require(nodeId);
	}

	@Transactional
	public NetworkNode transitions(String nodeId, NodeStatus next, String actorId) {
		if (next != NodeStatus.SUSPENDED && next != NodeStatus.QUARANTINED && next != NodeStatus.REVOKED) {
			throw new ApiException(400, "NODE_STATUS_INVALID", "Transicao administrativa invalida.");
		}
		NetworkNode node = require(nodeId);
		if (node.status() == NodeStatus.REVOKED) {
			throw new ApiException(409, "NODE_REVOKED", "No revogado nao volta: cadastre outro.");
		}
		nodes.updateStatus(nodeId, next, actorId, clock.instant());
		if (next == NodeStatus.REVOKED) {
			// Revogar o nó revoga as chaves dele na mesma transação: chave vigente de nó revogado
			// seria acesso válido por um caminho lateral.
			keyService.revokeAllForNode(nodeId, actorId);
			revogarCertificados(nodeId, actorId);
		}
		audit.record(actorId, "NODE_" + next.name(), nodeId, "{}");
		return require(nodeId);
	}

	/**
	 * Pausa voluntária do participante (brief §18, "pausar participação"): ele para de emprestar a
	 * máquina sem sair da rede.
	 *
	 * <p>Desconectar e pausar são coisas diferentes, e a diferença é a chave. Na desconexão o
	 * servidor sai e as credenciais caem — para voltar, só um admin reaprova. Na pausa o nó
	 * continua registrado, autenticando e batendo coração (o painel segue vendo a máquina viva e o
	 * que ela mede); o que ele deixa de receber é trabalho — {@code canOperate()} só é verdadeiro
	 * para {@code ACTIVE}, então a tarefa deixa de ser designada a ele em
	 * {@code GET /network/tasks/next} e a colocação de réplica passa a recusá-lo.</p>
	 *
	 * <p>Reversível por ele mesmo ({@link #resumeParticipation}): pausa que exige admin não é
	 * pausa, é suspensão. Idempotente — pausar duas vezes não gera efeito duplo nem auditoria
	 * duplicada.</p>
	 */
	@Transactional
	public NetworkNode pauseParticipation(String nodeId, String ownerUserId) {
		NetworkNode node = requireOwned(nodeId, ownerUserId);
		if (node.status() == NodeStatus.PAUSED) {
			return node;
		}
		if (node.status() != NodeStatus.ACTIVE) {
			// Parado não pode ficar mais parado: PENDING_APPROVAL não começou, e SUSPENDED,
			// QUARANTINED e REVOKED são decisões de outro (ou terminais). Rebaixá-los a PAUSED
			// apagaria a razão — e a pausa devolve o nó a ACTIVE, o que daria a volta por cima de
			// uma suspensão ou de uma quarentena.
			throw new ApiException(409, "NODE_NOT_PAUSABLE", "So um no ativo pode ser pausado.");
		}
		nodes.updateStatus(nodeId, NodeStatus.PAUSED, ownerUserId, clock.instant());
		audit.record(ownerUserId, "NODE_PAUSED", nodeId, "{\"voluntary\":true}");
		return require(nodeId);
	}

	/**
	 * Retomada pelo próprio participante. Só um nó {@code PAUSED} volta por aqui: suspenso,
	 * em quarentena ou pendente continuam sendo decisão administrativa, e devolvê-los a
	 * {@code ACTIVE} por esta porta contornaria a regra 3 (nenhum nó opera sem autorização humana).
	 *
	 * <p>Se a região do nó foi evacuada no meio, ele volta a {@code ACTIVE} e continua sem receber
	 * tarefa — a região é decisão humana e a retomada da pausa não a desfaz.</p>
	 */
	@Transactional
	public NetworkNode resumeParticipation(String nodeId, String ownerUserId) {
		NetworkNode node = requireOwned(nodeId, ownerUserId);
		if (node.status() == NodeStatus.ACTIVE) {
			return node;
		}
		if (node.status() != NodeStatus.PAUSED) {
			throw new ApiException(409, "NODE_NOT_RESUMABLE", "So um no pausado pode ser retomado.");
		}
		nodes.updateStatus(nodeId, NodeStatus.ACTIVE, ownerUserId, clock.instant());
		audit.record(ownerUserId, "NODE_RESUMED", nodeId, "{\"voluntary\":true}");
		return require(nodeId);
	}

	/** O nó do participante, ou 404 — 403 confirmaria que o id existe. */
	/** Revoga o certificado do nó junto com a chave. Nó sem certificado é caso normal, não erro. */
	private void revogarCertificados(String nodeId, String actorId) {
		if (certificates != null) {
			certificates.revokeAllForNode(nodeId, actorId);
		}
	}

	private NetworkNode requireOwned(String nodeId, String ownerUserId) {
		NetworkNode node = require(nodeId);
		if (node.isBrowser() || !node.ownerUserId().equals(ownerUserId)) {
			// Dispositivo BROWSER não é servidor: as operações de participante de servidor não o
			// alcançam (ele tem ciclo de vida e rotas próprias em /network/browser-nodes).
			throw new ApiException(404, "NODE_UNKNOWN", "No nao encontrado.");
		}
		if (node.status() == NodeStatus.REVOKED) {
			throw new ApiException(409, "NODE_REVOKED", "No revogado nao muda.");
		}
		return node;
	}

	/**
	 * Desconexão voluntária do participante (interface do participante, não o painel). Suspensão
	 * reversível — revogação continua sendo decisão administrativa —, com as chaves vigentes caindo
	 * na mesma transação, como na revogação: servidor desligado a próprio pedido não pode continuar
	 * autenticando até alguém do admin notar. O ator da auditoria é o próprio participante.
	 */
	@Transactional
	public NetworkNode disconnectVoluntarily(String nodeId, String ownerUserId) {
		NetworkNode node = require(nodeId);
		if (node.isBrowser() || !node.ownerUserId().equals(ownerUserId)) {
			// Nó de outro participante — ou dispositivo BROWSER — é 404, não 403: 403 confirmaria
			// que o id existe.
			throw new ApiException(404, "NODE_UNKNOWN", "No nao encontrado.");
		}
		if (node.status() == NodeStatus.REVOKED) {
			throw new ApiException(409, "NODE_REVOKED", "No revogado nao muda.");
		}
		if (node.status() != NodeStatus.SUSPENDED) {
			nodes.updateStatus(nodeId, NodeStatus.SUSPENDED, ownerUserId, clock.instant());
			keyService.revokeAllForNode(nodeId, ownerUserId);
			revogarCertificados(nodeId, ownerUserId);
			audit.record(ownerUserId, "NODE_DISCONNECTED", nodeId, "{\"voluntary\":true}");
		}
		return require(nodeId);
	}

	/**
	 * Redefine o que o participante cede. A rede respeita o limite declarado (concorrência é o
	 * teto de CPU; memória observada contra o declarado tira o nó do balanceamento), e mudar o que
	 * foi combinado é mudança de permissão: a config assinada carrega os limites, então o contrato
	 * novo só vale com versão nova — o UPDATE soma 1 em {@code configVersion}.
	 */
	@Transactional
	public NetworkNode capacity(String nodeId, Integer cpuCores, Integer memoryMb, Integer diskMb,
			Integer bandwidthMbps, String actorId) {
		return capacity(nodeId, cpuCores, memoryMb, diskMb, bandwidthMbps, actorId, "NODE_CAPACITY_CHANGED");
	}

	/**
	 * O participante redefinindo o que cede no próprio nó (brief §18: "definir capacidade máxima",
	 * "definir limites de banda").
	 *
	 * <p>Reusa exatamente a mesma escrita do admin — a mudança compõe {@code configVersion} e o
	 * runtime aplica na próxima leitura da config assinada. A diferença é só o ator.</p>
	 *
	 * <p>O participante pode <b>subir e descer</b> os próprios limites: o declarado é o que a
	 * máquina dele cede, e o brief diz que ele "deverá conseguir controlar a utilização de sua
	 * infraestrutura". Um teto que só o admin sobe obrigaria o participante a pedir licença para
	 * emprestar mais da própria máquina.</p>
	 *
	 * <p>O que ele <b>não</b> pode mudar por esta porta é o perfil: perfil é permissão de tipo de
	 * tarefa, e continua decisão administrativa ({@link #profiles}).</p>
	 */
	@Transactional
	public NetworkNode participantCapacity(String nodeId, String ownerUserId, Integer cpuCores, Integer memoryMb,
			Integer diskMb, Integer bandwidthMbps) {
		requireOwned(nodeId, ownerUserId);
		return capacity(nodeId, cpuCores, memoryMb, diskMb, bandwidthMbps, ownerUserId,
			"NODE_CAPACITY_CHANGED_BY_PARTICIPANT");
	}

	private NetworkNode capacity(String nodeId, Integer cpuCores, Integer memoryMb, Integer diskMb,
			Integer bandwidthMbps, String actorId, String action) {
		if (anyNegative(cpuCores, memoryMb, diskMb, bandwidthMbps)) {
			throw new ApiException(400, "NODE_CAPACITY_INVALID", "Capacidade nao pode ser negativa.");
		}
		NetworkNode node = require(nodeId);
		requireNotRevoked(node);
		nodes.updateContract(nodeId,
			cpuCores != null ? cpuCores : node.declaredCpuCores(),
			memoryMb != null ? memoryMb : node.declaredMemoryMb(),
			diskMb != null ? diskMb : node.declaredDiskMb(),
			bandwidthMbps != null ? bandwidthMbps : node.declaredBandwidthMbps(),
			node.profiles().stream().toList(), clock.instant());
		audit.record(actorId, action, nodeId, "{\"cpuCores\":" + (cpuCores == null ? "null" : cpuCores)
			+ ",\"memoryMb\":" + (memoryMb == null ? "null" : memoryMb) + ",\"diskMb\":"
			+ (diskMb == null ? "null" : diskMb) + ",\"bandwidthMbps\":"
			+ (bandwidthMbps == null ? "null" : bandwidthMbps) + "}");
		return require(nodeId);
	}

	/**
	 * Banda própria de um tipo de storage node (brief §6). Reversível pelo participante; o tipo já
	 * tem de estar entre os perfis dele (quem confere é {@code NetworkParticipantService}).
	 *
	 * <p>A mudança compõe {@code configVersion}: a lista entra na config assinada (formato 7), e
	 * sem versão nova o runtime continuaria aplicando a banda anterior.</p>
	 */
	@Transactional
	public NetworkNode setStorageBandwidth(String nodeId, String ownerUserId, StorageNodeKind kind, int mbps) {
		NetworkNode node = requireOwned(nodeId, ownerUserId);
		storageBandwidth.put(nodeId, kind, mbps);
		nodes.touchConfig(nodeId, clock.instant());
		audit.record(ownerUserId, "NODE_STORAGE_BANDWIDTH_CHANGED", nodeId,
			"{\"kind\":\"" + kind.name() + "\",\"bandwidthMbps\":" + mbps + "}");
		return require(node.id());
	}

	/** Remove a banda própria do tipo: ele volta a usar a banda geral do nó. */
	@Transactional
	public NetworkNode removeStorageBandwidth(String nodeId, String ownerUserId, StorageNodeKind kind) {
		NetworkNode node = requireOwned(nodeId, ownerUserId);
		storageBandwidth.remove(nodeId, kind);
		nodes.touchConfig(nodeId, clock.instant());
		audit.record(ownerUserId, "NODE_STORAGE_BANDWIDTH_REMOVED", nodeId, "{\"kind\":\"" + kind.name() + "\"}");
		return require(node.id());
	}

	/**
	 * Redefine os perfis autorizados. Perfis decidem quais tipos de tarefa o nó recebe e o que vai
	 * na config assinada, então a mudança também compõe versão, e o runtime aplica na próxima
	 * leitura. Uma lista vazia não é erro: é como se tira tarefa de um nó sem suspendê-lo.
	 */
	@Transactional
	public NetworkNode profiles(String nodeId, List<NodeProfile> next, String actorId) {
		NetworkNode node = require(nodeId);
		requireNotRevoked(node);
		nodes.updateContract(nodeId, node.declaredCpuCores(), node.declaredMemoryMb(), node.declaredDiskMb(),
			node.declaredBandwidthMbps(), next, clock.instant());
		audit.record(actorId, "NODE_PROFILES_CHANGED", nodeId,
			next.stream().map(Enum::name).sorted().collect(java.util.stream.Collectors.joining(",", "[", "]")));
		return require(nodeId);
	}

	private static void requireNotRevoked(NetworkNode node) {
		if (node.status() == NodeStatus.REVOKED) {
			throw new ApiException(409, "NODE_REVOKED", "No revogado nao muda: cadastre outro.");
		}
	}

	private static boolean anyNegative(Integer... values) {
		for (Integer value : values) {
			if (value != null && value < 0) {
				return true;
			}
		}
		return false;
	}

	private static void requireOperable(NetworkNode node) {
		if (node.status() == NodeStatus.REVOKED) {
			throw new ApiException(403, "NODE_REVOKED", "No revogado.");
		}
		if (node.status() == NodeStatus.QUARANTINED) {
			throw new ApiException(403, "NODE_QUARANTINED", "No em quarentena.");
		}
		if (node.status() == NodeStatus.SUSPENDED) {
			throw new ApiException(403, "NODE_SUSPENDED", "No suspenso.");
		}
		if (node.status() == NodeStatus.PENDING_APPROVAL) {
			throw new ApiException(403, "NODE_PENDING_APPROVAL", "No aguardando aprovacao.");
		}
	}

	static Set<NodeProfile> parseProfiles(String csv) {
		if (csv == null || csv.isBlank()) {
			return Set.of();
		}
		try {
			return java.util.Arrays.stream(csv.split(","))
				.map(String::trim)
				.filter(item -> !item.isEmpty())
				.map(NodeProfile::valueOf)
				.collect(java.util.stream.Collectors.toUnmodifiableSet());
		}
		catch (IllegalArgumentException unknown) {
			throw new ApiException(400, "NODE_PROFILES_INVALID", "Perfil de no desconhecido.");
		}
	}

	public record IssuedToken(String token, Instant expiresAt) {
	}

	public record EnrollCommand(String provisionToken, String region, String country, int cpuCores, int memoryMb,
			int diskMb, int bandwidthMbps) {
	}

	public record HeartbeatCommand(String runtimeVersion, Double cpuPercent, Integer memoryMb,
			Integer memoryAvailableMb, Integer runningTasks, Long diskFreeMb, Long diskTotalMb, Double diskIops,
			Double diskLatencyMs, BigDecimal temperatureC, Long contentUsedMb, Long bytesInMb, Long bytesOutMb,
			Integer threads, Long swapUsedMb, Double memoryPressurePercent, Integer observedTerm,
			String observedIp) {

		/**
		 * Heartbeat de runtime anterior ao tráfego medido (V345): os dois contadores ficam nulos.
		 *
		 * <p>Nulo é "não mediu", nunca zero — zero afirmaria tráfego nenhum e o painel do participante
		 * (§18, "consultar tráfego") mostraria um número inventado para quem simplesmente roda uma
		 * versão antiga.</p>
		 */
		public HeartbeatCommand(String runtimeVersion, Double cpuPercent, Integer memoryMb,
				Integer runningTasks, Long diskFreeMb, Long diskTotalMb, Long contentUsedMb, Integer observedTerm) {
			this(runtimeVersion, cpuPercent, memoryMb, null, runningTasks, diskFreeMb, diskTotalMb, null, null,
				null, contentUsedMb, null, null, null, null, null, observedTerm, null);
		}

		/**
		 * Heartbeat de runtime que ainda não mede o tamanho do volume (anterior ao formato 6).
		 *
		 * <p>O total fica desconhecido — não {@code 0}, que afirmaria um disco de tamanho zero — e o
		 * campo da V343 continua nulo até o nó subir com o runtime novo. Servidor que não envia o
		 * tamanho não tem reserva calculável, e o painel diz isso em vez de inventar.</p>
		 */
		public HeartbeatCommand(String runtimeVersion, Double cpuPercent, Integer memoryMb,
				Integer runningTasks, Long diskFreeMb, Long diskTotalMb, Integer observedTerm) {
			this(runtimeVersion, cpuPercent, memoryMb, null, runningTasks, diskFreeMb, diskTotalMb, null, null,
				null, null, null, null, null, null, null, observedTerm, null);
		}

		/**
		 * Heartbeat de runtime que também não mede o uso do conteúdo nem o I/O de disco (anterior à
		 * V344/V381).
		 *
		 * <p>O uso fica desconhecido e o painel diz isso; o teto e o livre continuam valendo para
		 * todas as decisões que já os usavam. Sem I/O medido, IOPS e latência ficam nulos — e não
		 * zero, que afirmaria um disco parado.</p>
		 */
		public HeartbeatCommand(String runtimeVersion, Double cpuPercent, Integer memoryMb,
				Integer runningTasks, Long diskFreeMb, Integer observedTerm) {
			this(runtimeVersion, cpuPercent, memoryMb, null, runningTasks, diskFreeMb, null, null, null,
				null, null, null, null, null, null, null, observedTerm, null);
		}
	}
}
