package com.socialcoisa.rede.network.application;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.network.application.port.out.NetworkNodeRepository;
import com.socialcoisa.rede.network.application.port.out.NetworkStateRepository;
import com.socialcoisa.rede.network.application.port.out.NetworkTaskRepository;
import com.socialcoisa.rede.network.domain.DataClass;
import com.socialcoisa.rede.network.domain.NetworkHealth;
import com.socialcoisa.rede.network.domain.NetworkMode;
import com.socialcoisa.rede.network.domain.NetworkNode;
import com.socialcoisa.rede.network.domain.NetworkRegions;
import com.socialcoisa.rede.network.domain.NodeProfile;
import com.socialcoisa.rede.network.domain.TaskType;
import com.socialcoisa.rede.shared.audit.AuditTrail;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Modo operacional da rede, calculado a partir de números medidos.
 *
 * <p>O critério é a fila contra a capacidade: quantas tarefas esperam e quantas vagas os nós vivos
 * oferecem agora. Se a fila passa do limiar de vagas, a rede entra em {@code HIGH_LOAD}; quando
 * volta abaixo do limiar de saída, volta a {@code NORMAL}. Os dois limiares são diferentes de
 * propósito — um limiar só faria o modo piscar a cada tarefa que entra e sai.</p>
 *
 * <p>{@code DEGRADED} e {@code EMERGENCY} são decisão humana: dependência crítica instável não é
 * algo que o Control Plane mede, e o cálculo automático nunca os desfaz — automação desfazendo uma
 * decisão de incidente é como o incidente volta. {@code RECOVERY} começa por decisão humana (ou por
 * saída de {@code HIGH_LOAD}, quando configurado) e <b>termina por número</b>: fila abaixo do
 * limiar de saída devolve {@code NORMAL}, senão a recuperação viraria um modo esquecido.</p>
 */
@Service
public class NetworkModeService {

	private static final Logger LOG = LoggerFactory.getLogger(NetworkModeService.class);

	private final NetworkStateRepository state;
	private final NetworkTaskRepository tasks;
	private final NetworkNodeRepository nodes;
	private final NetworkRegionService regions;
	private final AuditTrail audit;
	private final ChangeCaptureReadinessService capture;
	private final ContentReconcileService reconcile;
	private final Clock clock;
	private final double enterRatio;
	private final double exitRatio;

	NetworkModeService(NetworkStateRepository state, NetworkTaskRepository tasks, NetworkNodeRepository nodes,
			NetworkRegionService regions, AuditTrail audit, ChangeCaptureReadinessService capture,
			ContentReconcileService reconcile, Clock clock,
			@Value("${rede.network.mode.high-load-enter-ratio:1.0}") double enterRatio,
			@Value("${rede.network.mode.high-load-exit-ratio:0.5}") double exitRatio) {
		this.state = state;
		this.tasks = tasks;
		this.nodes = nodes;
		this.regions = regions;
		this.audit = audit;
		this.capture = capture;
		this.reconcile = reconcile;
		this.clock = clock;
		this.enterRatio = enterRatio;
		this.exitRatio = exitRatio;
	}

	@Transactional(readOnly = true)
	public NetworkMode current() {
		return state.current().map(NetworkStateRepository.StateRecord::mode).orElse(NetworkMode.NORMAL);
	}

	/**
	 * Transição por decisão humana. Só os modos de incidente e de recuperação são acionáveis à mão —
	 * {@code NORMAL} e {@code HIGH_LOAD} pertencem ao cálculo medido, e um admin "forçando NORMAL"
	 * com a fila cheia seria a automação readmitindo na próxima varredura com aparência de decisão.
	 *
	 * <p>A transição é auditada com o ator, o modo anterior e o motivo declarado; exigir motivo é o
	 * que impede "ativei EMERGENCY para ver o que acontece" sem registro.</p>
	 */
	@Transactional
	public NetworkMode declare(String actorId, NetworkMode next, String declaredReason) {
		if (next == null || !next.manual()) {
			throw new ApiException(400, "NETWORK_MODE_NOT_MANUAL",
				"Modo sem acionamento manual: NORMAL e HIGH_LOAD seguem o calculo medido.");
		}
		if (declaredReason == null || declaredReason.isBlank()) {
			throw new ApiException(400, "NETWORK_MODE_REASON_REQUIRED", "Declare o motivo da transicao.");
		}
		NetworkMode current = current();
		if (current == next) {
			return current;
		}
		String reason = "manual por " + actorId + ": " + declaredReason.trim();
		state.setMode(next, reason, clock.instant());
		audit.record(actorId, "NETWORK_MODE_" + next.name(), "global",
			"{\"from\":\"" + current.name() + "\",\"reason\":\"" + escape(declaredReason.trim()) + "\"}");
		LOG.info("Modo da rede {} -> {} ({})", current, next, reason);
		return next;
	}

	/**
	 * Recalcula o modo. Devolve o modo vigente depois do cálculo.
	 *
	 * <p>A transição é auditada com o número que a motivou: sem isso, "entrou em HIGH_LOAD" não diz
	 * nada a quem investiga depois.</p>
	 */
	@Transactional
	public NetworkMode evaluate() {
		Instant now = clock.instant();
		NetworkMode current = current();
		if (!current.automatic()) {
			// Modo de incidente humano: a automação não desfaz decisão.
			return current;
		}
		Capacity capacity = computeCapacity(now, pendingDemand());
		long pending = capacity.pending();
		long slots = capacity.effective();
		double ratio = slots == 0 ? (pending == 0 ? 0 : Double.MAX_VALUE) : (double) pending / slots;
		NetworkMode next = current;
		if (current == NetworkMode.NORMAL && ratio >= enterRatio) {
			next = NetworkMode.HIGH_LOAD;
		}
		else if (current == NetworkMode.HIGH_LOAD && ratio <= exitRatio) {
			next = NetworkMode.NORMAL;
		}
		else if (current == NetworkMode.RECOVERY && ratio <= exitRatio) {
			// RECOVERY termina por número: recuperação que ninguém encerra vira modo esquecido, com o
			// despacho pela metade para sempre.
			next = NetworkMode.NORMAL;
		}
		if (next != current) {
			// Sem capacidade a razão é infinita, e formatar Double.MAX_VALUE com duas casas gera mais
			// de 300 caracteres — a coluna reason é varchar(200) e a transição falharia exatamente no
			// caso de rede sem vaga. O texto diz o que importa sem inventar número.
			String reason = "fila=" + pending + " vagas=" + slots + " razao="
				+ (slots == 0 ? "sem-vagas" : String.format("%.2f", ratio));
			state.setMode(next, reason, now);
			audit.record("system", "NETWORK_MODE_" + next.name(), "global",
				"{\"pending\":" + pending + ",\"capacity\":" + slots + "}");
			LOG.info("Modo da rede {} -> {} ({})", current, next, reason);
		}
		// O que a rede MEDE de si mesma e que a deixa degradada. DEGRADED não é um modo que a
		// automação desfaz (ele não é `automatic`), então a evidência que dura tem de ser GRAVADA:
		// devolvê-la apenas no retorno deixaria a rede degradada neste pedido e NORMAL no seguinte —
		// a transição existiria só enquanto alguém perguntasse.
		NetworkMode.HealthSignal signal = healthSignal();
		NetworkMode effective = next.degradedBy(signal);
		// A condição é "o efetivo difere do que ACABOU de ser gravado", não "next == current": quando
		// a carga leva a HIGH_LOAD no mesmo passo em que há evidência, o primeiro bloco grava
		// HIGH_LOAD e esta guarda antiga não gravava o DEGRADED — ele existia só no retorno.
		if (effective != next && effective != current) {
			String reason = "evidencia=" + signal.name();
			state.setMode(effective, reason, now);
			audit.record("system", "NETWORK_MODE_" + effective.name(), "global",
				"{\"from\":\"" + current.name() + "\",\"evidence\":\"" + signal.name() + "\"}");
			LOG.info("Modo da rede {} -> {} ({})", current, effective, reason);
		}
		return effective;
	}

	/**
	 * A evidência de degradação, do que foi medido.
	 *
	 * <p>A captura só conta quando a instalação <b>declarou</b> exigir
	 * ({@code rede.network.change-capture.required}); "não sei" do banco não é defeito. A
	 * divergência vem de {@link ContentReconcileService#countDivergent()}, a mesma contagem que o
	 * painel mostra — duas contas para a mesma divergência seriam duas respostas ao mesmo alerta.</p>
	 */
	NetworkMode.HealthSignal healthSignal() {
		return networkHealth().signal();
	}

	/**
	 * O quadro de saúde medido da rede. Público para o painel: o alerta <b>tem</b> de dizer a mesma
	 * evidência que levou o modo a {@code DEGRADED} — duas contas seriam duas respostas ao mesmo
	 * alerta, e a divergência poderia aparecer num lugar e não no outro.
	 */
	@Transactional(readOnly = true)
	public NetworkHealth networkHealth() {
		return medir(capture, reconcile.countDivergent());
	}

	/** A conta, sem Spring: usada pelo serviço e testável sozinha (o painel é quem consome). */
	static NetworkHealth medir(ChangeCaptureReadinessService capture, long divergentes) {
		boolean required = capture.required();
		// "Não sei" do banco não vira NOT_READY: só chamamos check() quando a captura é exigida.
		String captureState = !required ? "NOT_USED" : (capture.check().ready() ? "READY" : "NOT_READY");
		return new NetworkHealth(divergentes, required, captureState);
	}

	/** Motivo entra em metadata JSON: aspas e barra do texto humano não podem quebrar o JSON. */
	private static String escape(String text) {
		return text.replace("\\", "\\\\").replace("\"", "\\\"");
	}

	/**
	 * A capacidade que o modo usa e o painel mostra: vagas livres por classe de dado e a parcela
	 * efetivamente utilizável pela fila pendente. A mesma conta alimenta {@link #evaluate()} e
	 * {@code GET /admin/network/mode/capacity} — duas contas seriam duas respostas para a mesma
	 * pergunta.
	 */
	@Transactional(readOnly = true)
	public Capacity capacity() {
		return computeCapacity(clock.instant(), pendingDemand());
	}

	/** Demanda pendente por (tipo, classe de dado), em ordem estável para o painel e os testes. */
	private List<NetworkTaskRepository.TypeClassCount> pendingDemand() {
		List<NetworkTaskRepository.TypeClassCount> cells = tasks.countPendingByTypeAndClass();
		if (cells == null || cells.isEmpty()) {
			return List.of();
		}
		return cells.stream()
			.filter(cell -> cell.tasks() > 0)
			.sorted(Comparator.comparingInt((NetworkTaskRepository.TypeClassCount cell) -> cell.dataClass().ordinal())
				.thenComparingInt(cell -> cell.taskType().ordinal()))
			.toList();
	}

	/**
	 * Capacidade efetiva da rede agora.
	 *
	 * <p>Vagas livres somadas dos nós vivos (ACTIVE, SERVER) sem saturação, sem teto de memória, sem
	 * quarentena e fora de região evacuada, descontando os claims ainda não reportados no heartbeat.
	 * A classe de dado entra no filtro como entra no despacho ({@link NetworkNode#accepts}): dado que
	 * não pode sair da infraestrutura autorizada só usa vaga de nó {@code NODE_LOCAL}. Com fila, um
	 * tipo (tipo, classe) sem nenhum nó capaz com vaga zera a capacidade efetiva — a fila está presa
	 * e o modo precisa entrar em {@code HIGH_LOAD}; sem fila, a efetiva é a soma de todas as vagas.</p>
	 */
	private Capacity computeCapacity(Instant now, List<NetworkTaskRepository.TypeClassCount> demand) {
		List<NetworkNode> candidates = nodes.findCandidates(now.minusSeconds(180), 200);
		// Região evacuada não promete vaga: o nó dela está ACTIVE e manda heartbeat, mas não executa
		// enquanto a região estiver fora. Contá-lo faria a razão fila/vagas parecer folgada justamente
		// durante o incidente — o mesmo defeito que excluir nó saturado e em quarentena já corrigiu.
		List<String> evacuated = regions.outOfService();
		Map<String, Integer> unreported = unreportedClaims(candidates, now);
		Map<String, Integer> freeByNode = new HashMap<>();
		List<NetworkNode> healthy = new ArrayList<>();
		for (NetworkNode node : candidates) {
			if (node.saturated() || node.memoryExhausted() || node.quarantined(now)
					|| NetworkRegions.outOfService(evacuated, node.region())) {
				continue;
			}
			int free = node.concurrencyLimit() - node.runningTasks() - unreported.getOrDefault(node.id(), 0);
			if (free > 0) {
				freeByNode.put(node.id(), free);
				healthy.add(node);
			}
		}
		long freeSlots = freeByNode.values().stream().mapToLong(Integer::longValue).sum();
		long pendingTotal = demand.stream().mapToLong(NetworkTaskRepository.TypeClassCount::tasks).sum();
		List<PendingDemand> pendingDemand = demand.stream()
			.map(cell -> new PendingDemand(cell.taskType(), cell.dataClass(), cell.tasks()))
			.toList();
		long effective;
		if (demand.isEmpty()) {
			effective = freeSlots;
		}
		else {
			boolean someDemandStranded = demand.stream()
				.anyMatch(cell -> healthy.stream()
					.noneMatch(node -> canServe(node, cell.taskType(), cell.dataClass())));
			effective = someDemandStranded ? 0
				: healthy.stream()
					.filter(node -> demand.stream()
						.anyMatch(cell -> canServe(node, cell.taskType(), cell.dataClass())))
					.mapToLong(node -> freeByNode.get(node.id()))
					.sum();
		}
		List<DataClassCapacity> byClass = new ArrayList<>();
		for (DataClass dataClass : DataClass.values()) {
			List<NetworkTaskRepository.TypeClassCount> classDemand = demand.stream()
				.filter(cell -> cell.dataClass() == dataClass)
				.toList();
			long classPending = classDemand.stream().mapToLong(NetworkTaskRepository.TypeClassCount::tasks).sum();
			List<NetworkNode> classNodes = healthy.stream()
				.filter(node -> acceptsClass(node, dataClass))
				.toList();
			long classFree = classNodes.stream().mapToLong(node -> freeByNode.get(node.id())).sum();
			long classEffective;
			if (classDemand.isEmpty()) {
				classEffective = classFree;
			}
			else {
				boolean stranded = classDemand.stream()
					.anyMatch(cell -> healthy.stream()
						.noneMatch(node -> canServe(node, cell.taskType(), cell.dataClass())));
				classEffective = stranded ? 0
					: healthy.stream()
						.filter(node -> classDemand.stream()
							.anyMatch(cell -> canServe(node, cell.taskType(), cell.dataClass())))
						.mapToLong(node -> freeByNode.get(node.id()))
						.sum();
			}
			byClass.add(new DataClassCapacity(dataClass, classNodes.size(), classFree, classPending, classEffective));
		}
		return new Capacity(freeSlots, effective, pendingTotal, List.copyOf(byClass), pendingDemand);
	}

	private static boolean acceptsClass(NetworkNode node, DataClass dataClass) {
		return node.canOperate()
			&& (dataClass.mayLeaveAuthorizedInfra() || node.profiles().contains(NodeProfile.NODE_LOCAL));
	}

	private static boolean canServe(NetworkNode node, TaskType type, DataClass dataClass) {
		if (dataClass == null || !node.accepts(type, dataClass) || !node.able(type.name())) {
			return false;
		}
		return !type.needsDisk() || !node.diskExhausted();
	}

	/**
	 * Claims vivos abertos depois do último heartbeat do nó: o nó ainda não os reportou em
	 * {@code observedRunningTasks}, então a vaga já está comprometida. Sem descontá-los, uma fila
	 * que acabou de ser designada deixaria a razão fila/vagas artificialmente baixa e a rede não
	 * entraria em {@code HIGH_LOAD} mesmo sem nenhuma vaga sobrando.
	 */
	private Map<String, Integer> unreportedClaims(List<NetworkNode> candidates, Instant now) {
		Map<String, Integer> reserved = new HashMap<>();
		if (candidates.isEmpty()) {
			return reserved;
		}
		Map<String, NetworkNode> byId = new HashMap<>();
		for (NetworkNode node : candidates) {
			byId.put(node.id(), node);
		}
		for (NetworkTaskRepository.InFlightClaim claim : tasks.listInFlightClaims(byId.keySet(), now)) {
			NetworkNode node = byId.get(claim.nodeId());
			if (node == null) {
				continue;
			}
			if (node.lastSeenAt() == null || claim.dispatchedAt() == null
				|| claim.dispatchedAt().isAfter(node.lastSeenAt())) {
				reserved.merge(claim.nodeId(), 1, Integer::sum);
			}
		}
		return reserved;
	}

	/**
	 * Capacidade efetiva da rede, com o recorte que a decisão do modo usa.
	 *
	 * @param freeSlots vagas livres de todos os nós saudáveis, sem olhar a fila
	 * @param effective vagas que conseguem atender a fila pendente agora; zero quando algum
	 *                  par (tipo, classe) pendente não tem nó capaz com vaga
	 * @param pending   total de tarefas pendentes
	 * @param byDataClass recorte por classe: vagas aceitas pela classe, pendentes, efetivas e nós
	 *                  saudáveis com vaga que aceitam a classe
	 * @param demand    demanda pendente por (tipo, classe), em ordem estável
	 */
	public record Capacity(long freeSlots, long effective, long pending, List<DataClassCapacity> byDataClass,
			List<PendingDemand> demand) {
	}

	/**
	 * Capacidade de uma classe de dado. {@code effective} é {@code freeSlots} quando não há fila
	 * daquela classe; com fila, só as vagas de nós que aceitam a classe e servem algum tipo
	 * pendente dela, e zero se algum tipo pendente da classe ficou sem nó capaz.
	 */
	public record DataClassCapacity(DataClass dataClass, int capableNodes, long freeSlots, long pending,
			long effective) {
	}

	/** Demanda pendente de um par tipo × classe de dado. */
	public record PendingDemand(TaskType type, DataClass dataClass, long pending) {
	}
}
