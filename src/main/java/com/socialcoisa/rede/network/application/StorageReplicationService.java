package com.socialcoisa.rede.network.application;

import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository;
import com.socialcoisa.rede.network.domain.NetworkNode;
import com.socialcoisa.rede.network.domain.NodeStatus;
import com.socialcoisa.rede.network.domain.StorageObject;
import com.socialcoisa.rede.network.domain.StorageObjectState;
import com.socialcoisa.rede.network.domain.StoragePlacement;
import com.socialcoisa.rede.network.domain.TaskType;
import com.socialcoisa.rede.shared.audit.AuditTrail;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * A gravação do corpo por um <b>nó</b> e a colocação na rede: quem recebe a cópia, quem a confirma
 * e o que fazer quando a cópia não confere.
 *
 * <p><b>O nó grava, o Control Plane registra.</b> O cliente faz o upload para o nó, o nó mede o que
 * gravou e avisa; aqui o medido é conferido contra o catálogo antes de virar durabilidade. A
 * confirmação divergente marca a cópia {@code STALE} e responde 409 — e a marca tem de sobreviver
 * ao erro, por isso a confirmação não é transacional: cada escrita é uma instrução única, gravada
 * antes do lançamento.</p>
 *
 * <p><b>A designação não é cópia.</b> As réplicas além da 0 entram como {@code PENDING_REMOTE} e só
 * viram {@code OK} quando o nó confirmar o que gravou. Contar a designação como durabilidade seria
 * dizer que o objeto está em três lugares quando está em um e dois prometeram.</p>
 */
@Service
public class StorageReplicationService {

	private final StorageCatalogService catalog;
	private final StorageCatalogRepository repository;
	private final StorageOwnerQuota quota;
	private final AuditTrail audit;
	private final Clock clock;

	StorageReplicationService(StorageCatalogService catalog, StorageCatalogRepository repository,
			StorageOwnerQuota quota, AuditTrail audit, Clock clock) {
		this.catalog = catalog;
		this.repository = repository;
		this.quota = quota;
		this.audit = audit;
		this.clock = clock;
	}

	/**
	 * Grava o corpo e mostra o que foi gravado: bytes e SHA-256 calculados ao atravessar o fluxo.
	 *
	 * <p>O corpo é lido uma vez. Não há cópia em memória do objeto inteiro — um arquivo de 5 GB
	 * passaria pelo fluxo em pedaços e, se exceder o teto, o resto é descartado sem gravar.</p>
	 */
	@Transactional
	public StorageCatalogService.Stored store(NetworkNode node, String objectId, InputStream body) {
		requireStorage(node);
		StorageObject object = catalog.byId(objectId)
			.orElseThrow(() -> new ApiException(404, "STORAGE_OBJECT_UNKNOWN", "Objeto nao encontrado no catalogo."));
		if (object.state() != StorageObjectState.PENDING) {
			throw new ApiException(409, "STORAGE_ALREADY_STORED", "O objeto ja tem copia confirmada.");
		}
		// O disco livre MEDIDO antes do corpo atravessar: um nó que declarou 2 TB e tem 40 GB passa
		// na checagem do declarado e enche o disco no meio do arquivo — o carregador fica com um
		// arquivo pela metade e as tarefas seguintes falham por um espaço que já se sabia escasso.
		// Recusar antes é o mesmo critério do teto de tamanho: não escrever o que se sabe que não
		// cabe. Sem medida (runtime antigo) não há o que comparar e o caminho segue como antes.
		// Isto é o disco da máquina. Abaixo, a recusa pelo que ESTE recebedor cedeu: são duas
		// réguas e a menor das duas manda, porque declarar 1,5 TB num disco de 2 TB com 500 GB de
		// uso alheio não é espaço livre para o Énóis.
		if (node.observedDiskFreeMb() != null
				&& node.observedDiskFreeMb() < StorageCatalogService.MIN_DISK_FREE_MB) {
			throw new ApiException(507, "STORAGE_NO_DISK_SPACE",
				"O no informa " + node.observedDiskFreeMb() + " MB livres, abaixo do minimo de "
					+ StorageCatalogService.MIN_DISK_FREE_MB + " MB para receber objeto.");
		}
		// O que o Énóis já ocupa aqui, pelo MAIOR entre o confirmado no catálogo e o medido pelo nó:
		// os dois são limites de baixo e usar o menor esconderia o que um deles já viu ocupado.
		long confirmadoMb = 0;
		for (StoragePlacement colocacao : catalog.placementsOn(node.id())) {
			if (colocacao.state() == StoragePlacement.State.OK) {
				confirmadoMb += (colocacao.bytes() / (1024 * 1024)) + 1;
			}
		}
		long usadoMb = node.observedContentUsedMb() == null ? 0 : node.observedContentUsedMb();
		long ocupadoMb = Math.max(confirmadoMb, usadoMb);
		// O teto só existe quando o participante declarou: declarado use zero para dizer "nada"
		// seria recusar toda gravação a quem só não informou, e é o cadastro do enroll (V305).
		if (node.declaredDiskMb() > 0
				&& node.declaredDiskMb() - ocupadoMb < StorageCatalogService.MIN_DISK_FREE_MB) {
			throw new ApiException(507, "STORAGE_NO_CEDENT_SPACE",
				"O no cedeu " + node.declaredDiskMb() + " MB e ja ocupa " + ocupadoMb
					+ " MB, abaixo do minimo de " + StorageCatalogService.MIN_DISK_FREE_MB
					+ " MB de folga para receber objeto.");
		}
		StorageBodyFiles.Spooled measured = catalog.measureBody(body);
		if (measured.bytes() == 0) {
			StorageBodyFiles.deleteQuietly(measured.temp());
			throw new ApiException(400, "STORAGE_EMPTY_BODY", "O corpo enviado esta vazio.");
		}
		if (measured.bytes() > catalog.maxObjectBytes()) {
			StorageBodyFiles.deleteQuietly(measured.temp());
			throw new ApiException(413, "STORAGE_OBJECT_TOO_LARGE",
				"O objeto excede o teto desta instalacao (" + catalog.maxObjectBytes() + " bytes).");
		}
		try {
			// Quem paga a cota é quem criou o objeto (`created_by`), não o nó que guardou os bytes.
			quota.exigir(object.createdBy(), measured.bytes());
		}
		catch (RuntimeException semCota) {
			StorageBodyFiles.deleteQuietly(measured.temp());
			throw semCota;
		}
		// O arquivo vai para o destino ANTES do catálogo: registrar "tem cópia" apontando para um
		// arquivo que ainda não existe daria um objeto servível sem bytes.
		catalog.storeBody(object.id(), measured);
		Instant now = clock.instant();
		if (!repository.markStored(object.id(), measured.bytes(), measured.sha256(), now)) {
			// Corrida: outra requisição confirmou o objeto entre a leitura e o update. A transição é
			// condicional no estado, então o perdedor descobre aqui em vez de sobrescrever o medido.
			// O arquivo recém-escrito sai: quem venceu gravou o dele no mesmo caminho. O backup também
			// sai — nesta corrida ele pode ser o de antes de outra gravação, e devolvê-lo passaria por
			// cima do que venceu.
			catalog.dropBody(object.id());
			catalog.soltarBackup(object.id());
			throw new ApiException(409, "STORAGE_ALREADY_STORED", "O objeto ja tem copia confirmada.");
		}
		repository.savePlacement(new StoragePlacement(object.id(), 0, node.id(), measured.bytes(), measured.sha256(),
			StoragePlacement.State.OK, now));
		// Quem pagou a cota foi quem criou o objeto (`created_by`), não o nó que guardou os bytes.
		quota.somarUso(object.createdBy(), measured.bytes());
		// A replica 0 e a do Control Plane. As demais sao DESIGNACAO, nao copia: o objeto entra no
		// catalogo do no escolhido como PENDING_REMOTE e so vira OK quando o no confirmar o que
		// gravou (markReplicaStored). Contar a designacao como durabilidade seria dizer que o
		// objeto esta em tres lugares quando esta em um e dois prometeram.
		designReplicas(object.id(), measured.bytes(), measured.sha256(), now);
		audit.record(node.id(), "STORAGE_OBJECT_STORED", object.id(),
			"{\"bucket\":\"" + StorageCatalogService.escape(object.bucket()) + "\",\"key\":\""
				+ StorageCatalogService.escape(object.key()) + "\",\"bytes\":"
				+ measured.bytes() + ",\"sha256\":\"" + measured.sha256() + "\"}");
		return new StorageCatalogService.Stored(object.id(), measured.bytes(), measured.sha256());
	}

	/**
	 * A réplica confirma a cópia: o nó que recebeu um objeto designado avisa que gravou. Só vale se
	 * a colocação daquele nó existir e estiver {@code PENDING_REMOTE} — confirmação de cópia que
	 * ninguém designou é um nó dizendo que tem um arquivo que o catálogo não pediu.
	 *
	 * <p>O que o nó declara (sha-256 e tamanho) é <b>conferido contra o medido no Control Plane</b>.
	 * Divergência é cópia corrompida: a linha fica {@code STALE} e responde 409, em vez de vender
	 * uma cópia íntegra que tem outro conteúdo.</p>
	 */
	public StoragePlacement confirmReplica(NetworkNode node, String objectId, long bytes, String sha256) {
		requireStorage(node);
		StorageObject object = catalog.byId(objectId)
			.orElseThrow(() -> new ApiException(404, "STORAGE_OBJECT_UNKNOWN", "Objeto nao encontrado no catalogo."));
		StoragePlacement colocacao = repository.placementOn(objectId, node.id())
			.orElseThrow(() -> new ApiException(403, "STORAGE_REPLICA_NOT_DESIGNATED",
				"Este no nao foi designado para este objeto."));
		if (colocacao.state() != StoragePlacement.State.PENDING_REMOTE) {
			throw new ApiException(409, "STORAGE_REPLICA_ALREADY_CONFIRMED",
				"Esta copia ja foi confirmada ou nao esta mais designada.");
		}
		if (object.sha256() == null || !object.sha256().equalsIgnoreCase(sha256) || object.bytes() != bytes) {
			// A marcacao de STALE tem de sobreviver ao 409. Com a confirmacao dentro de uma transacao,
			// o rollback desfazia esta gravacao e a linha voltava a PENDING_REMOTE: o no que gravou
			// lixo nunca aparecia como STALE para a varredura, e a divergencia ficava invisivel
			// justamente no registro dela. Por isso confirmReplica NAO e transacional: cada escrita
			// aqui e uma instrucao unica, e o que precisa persistir persistir antes do 409.
			marcarDivergente(objectId, colocacao, node.id(), bytes, sha256);
			throw new ApiException(409, "STORAGE_REPLICA_MISMATCH",
				"A copia declarada nao confere com o medido no Control Plane.");
		}
		Instant now = clock.instant();
		exigirCedeParaConfirmar(node, now);
		StoragePlacement confirmed = new StoragePlacement(objectId, colocacao.replica(), node.id(), bytes,
			object.sha256(), StoragePlacement.State.OK, now);
		repository.savePlacement(confirmed);
		audit.record(node.id(), "STORAGE_REPLICA_CONFIRMED", objectId,
			"{\"replica\":" + colocacao.replica() + ",\"bytes\":" + bytes + "}");
		return confirmed;
	}

	/**
	 * A confirmação respeita o teto que o nó declarou — a mesma régua da designação, aplicada no
	 * lugar onde o dado é <b>registrado</b> (doc 13 §5.4.1).
	 *
	 * <p>A checagem do runtime do nó protege o <b>disco</b> de quem cede; esta protege a <b>verdade
	 * do catálogo</b>. Sem ela, um nó que teve o cede reduzido depois da designação — ou um runtime
	 * antigo, sem o {@code disk_make_room} do §5.4.1 — gravava e confirmava a cópia, e o catálogo
	 * passava a afirmar durabilidade num espaço que o participante não autorizou. A colocação em
	 * {@code PENDING_REMOTE} já conta como reservada, então a folga é a que sobra para esta
	 * confirmação: acima de zero, cabe.</p>
	 */
	private void exigirCedeParaConfirmar(NetworkNode node, Instant now) {
		Long folga = catalog.cedentHeadroomMb(node, now);
		if (folga != null && folga < 0) {
			throw new ApiException(507, "STORAGE_NO_CEDENT_SPACE",
				"O no cedeu " + node.declaredDiskMb() + " MB e esta copia nao cabe no que resta; "
					+ "a copia nao foi confirmada.");
		}
	}

	/**
	 * O nó relê o próprio disco e devolve o que mediu: a lista de cópias suas que <b>não</b> conferem
	 * com o catálogo.
	 *
	 * <p>É o fecho do último ponto cego da varredura. A varredura do Control Plane só relê o disco
	 * <b>desta</b> instalação (§5.7): as cópias dos demais nós só podem ser conferidas pelo próprio
	 * nó, que é o único que tem acesso ao disco delas (NAT — o brief proíbe cadastrar endereço).</p>
	 *
	 * <p>O nó declara o medido; o Control Plane <b>confere</b> contra a colocação e só marca as
	 * cópias que <b>são</b> dele. Um nó não rebaixa a cópia de outro: a lista é filtrada por
	 * {@code node.id()} antes de qualquer escrita. O estado vai para {@code STALE} pelo mesmo caminho
	 * da confirmação divergente — a ação é a mesma (re-replicar, nunca apagar).</p>
	 *
	 * <p>Idempotente: cópia já {@code STALE} ou {@code GONE} não é regravada nem re-auditada. Um nó
	 * que reenvia o mesmo relatório não infla a auditoria nem muda o estado de novo.</p>
	 *
	 * @return quantas cópias foram marcadas {@code STALE} nesta chamada
	 */
	public int reportDirtyReplicas(NetworkNode node, List<Divergente> declaradas) {
		requireStorage(node);
		if (declaradas == null) {
			return 0;
		}
		int marcadas = 0;
		for (Divergente declarada : declaradas) {
			if (declarada == null || declarada.objectId() == null || declarada.objectId().isBlank()) {
				continue;
			}
			// Só a cópia DESTE nó. O filtro por dono é o que impede um nó de rebaixar a cópia de
			// outro: sem ele, a lista de entradas de qualquer nó serviria para derrubar o cluster.
			StoragePlacement minha = repository.placementOn(declarada.objectId(), node.id()).orElse(null);
			if (minha == null || minha.state() != StoragePlacement.State.OK) {
				continue;
			}
			// O nó declara o que mediu; o digest esperado vem do catálogo, nunca do relatório. Um
			// nó não escolhe contra o que é comparado.
			marcarDivergente(declarada.objectId(), minha, node.id(), minha.bytes(),
				declarada.actualSha256() == null ? "" : declarada.actualSha256());
			marcadas++;
		}
		return marcadas;
	}

	/** O que um nó mediu no próprio disco e que não confere com o catálogo. */
	public record Divergente(String objectId, String actualSha256) {
	}

	/**
	 * Grava a cópia como divergente: o chamador lança logo em seguida, e a porta de entrada
	 * ({@code confirmReplica}) não é transacional — cada escrita é uma instrução única, e o registro
	 * persiste antes do 409. É a mesma razão pela qual o desfecho de tarefa do módulo grava antes de
	 * responder erro: o que deu errado precisa ficar registrado mesmo quando a operação falha.
	 */
	private void marcarDivergente(String objectId, StoragePlacement colocacao, String nodeId, long bytes,
			String sha256) {
		Instant now = clock.instant();
		repository.savePlacement(new StoragePlacement(objectId, colocacao.replica(), nodeId, bytes, sha256,
			StoragePlacement.State.STALE, now));
		audit.record(nodeId, "STORAGE_REPLICA_MISMATCH", objectId,
			"{\"declaredSha256\":\"" + StorageCatalogService.escape(sha256) + "\",\"declaredBytes\":" + bytes + "}");
	}

	/**
	 * Registra quem deve receber cópia do objeto. Não falha quando não há nó adequado: o objeto já
	 * está gravado e servível com uma cópia, e a réplica que falta é uma pendência de durabilidade,
	 * não um erro do upload. A colocação fica visível em {@code /placements} como PENDING_REMOTE,
	 * e é essa linha que uma varredura ou uma retomada encontra.
	 */
	void designReplicas(String objectId, long bytes, String sha256, Instant now) {
		List<NetworkNode> chosen = catalog.chooseReplicas(objectId, bytes, now);
		int replica = 1;
		for (NetworkNode node : chosen) {
			repository.savePlacement(new StoragePlacement(objectId, replica++, node.id(), bytes, sha256,
				StoragePlacement.State.PENDING_REMOTE, now));
			audit.record("system", "STORAGE_REPLICA_DESIGNATED", objectId,
				"{\"node\":\"" + StorageCatalogService.escape(node.id()) + "\",\"bytes\":" + bytes + "}");
		}
	}

	/** Um nó só grava objeto se carrega o perfil de storage — disco não dá permissão. */
	private static void requireStorage(NetworkNode node) {
		if (node.status() != NodeStatus.ACTIVE) {
			throw new ApiException(403, "NODE_NOT_OPERABLE", "O no precisa estar ativo.");
		}
		if (!TaskType.OBJECT_PUT.allowedFor(node.profiles())) {
			throw new ApiException(403, "NODE_PROFILE_REQUIRED", "O no nao tem o perfil de armazenamento.");
		}
	}
}