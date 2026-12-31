package com.socialcoisa.rede.network.application.port.out;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.socialcoisa.rede.network.domain.DataClass;
import com.socialcoisa.rede.network.domain.NetworkTask;
import com.socialcoisa.rede.network.domain.TaskStatus;
import com.socialcoisa.rede.network.domain.TaskType;

/**
 * Persistência das tarefas distribuídas. Só o Control Plane toca aqui; nenhum nó externo tem
 * acesso a esta tabela (ADR-005).
 *
 * <p>As transições são condicionais de propósito: {@code claim} e {@code complete} devolvem quantas
 * linhas mudaram, e zero significa "outra rodada chegou primeiro". Ler e depois gravar deixaria uma
 * janela em que duas instâncias designam a mesma tarefa.</p>
 */
public interface NetworkTaskRepository {

	Optional<NetworkTask> findById(String id);

	/** Tarefa já criada com esta chave de idempotência, se houver. */
	Optional<NetworkTask> findByIdempotencyKey(String idempotencyKey);

	/**
	 * Cria a tarefa em PENDING. Idempotente pela chave: a mesma chave não cria duas tarefas.
	 *
	 * <p>{@code region} é a preferência de origem do pedido e pode ser null (sem preferência); ela
	 * não restringe quem pode executar, só a ordem entre os elegíveis (ADR-012).</p>
	 */
	void create(String id, TaskType type, String idempotencyKey, String payload, DataClass dataClass,
			String region, String targetNodeId, Instant deadline, Instant nextAttemptAt, Instant now);

	/** Tarefas na fila, elegíveis agora, mais antigas primeiro. */
	List<NetworkTask> findDispatchable(Instant now, int limit);

	/** Tarefas designadas cujo claim venceu: o nó caiu no meio. */
	List<NetworkTask> findAbandoned(Instant now, int limit);

	/** Tarefas designadas e ainda dentro do claim, para o nó buscar o que é dele. */
	List<NetworkTask> findAssignedTo(String nodeId, Instant now, int limit);

	/**
	 * Tarefas designadas com claim vigente, só com nó e instante da designação. O despacho usa para
	 * contar o que foi entregue depois do último heartbeat do nó e ainda não aparece em
	 * {@code observedRunningTasks}; sem isso, rodadas seguidas antes do próximo heartbeat
	 * multiplicavam a mesma vaga declarada.
	 */
	List<InFlightClaim> listInFlightClaims(Collection<String> nodeIds, Instant now);

	/** Uma designação ainda viva: quem recebeu e quando o claim foi aberto. */
	record InFlightClaim(String nodeId, Instant dispatchedAt) {
	}

	/**
	 * Tarefas com alvo que ainda podem ser designadas — a leitura que rearma a aquisição periódica.
	 *
	 * <p>Existe para responder "já existe pedido em aberto para este nó?" sem varrer a fila: o alvo
	 * é do nó, e um nó de borda novo não tem pedido nenhum até alguém pedir.</p>
	 */
	List<NetworkTask> findPendingTargeted(String targetNodeId, Instant now, int limit);

	/** Quantos pedidos em aberto o nó tem — a conta que decide se vale enfileirar outro. */
	long countOpenTargeted(String targetNodeId, Instant now);

	/**
	 * Tarefas designadas a nós que perderam o direito de operar (suspenso, em quarentena, revogado),
	 * com claim ainda vigente.
	 *
	 * <p>É o insumo da drenagem: ler só o claim vencido deixaria a tarefa esperando um nó que já não
	 * autentica, e ela só sairia quando o prazo vencesse — dois minutos por padrão.</p>
	 */
	List<NetworkTask> findOnNonOperatingNodes(Instant now, int limit);

	/** Quantas tarefas estão nessa situação — o número do painel, sem paginar. */
	long countOnNonOperatingNodes(Instant now);

	/**
	 * Tarefas designadas a nós de regiões declaradas fora de operação (V318), com claim vigente.
	 *
	 * <p>Complementa {@link #findOnNonOperatingNodes} e não repete: lá o critério é o <b>status do
	 * nó</b>, aqui é a <b>região ter sido evacuada</b> — o nó continua {@code ACTIVE} e a drenagem
	 * existente não o vê. Sem esta leitura, evacuar uma região deixaria as tarefas na mão dos nós
	 * dela até o claim vencer, e a fila do desastre custaria dois minutos por tarefa.</p>
	 *
	 * <p>A coleção é a lista de regiões já normalizada (minúsculas, sem espaços), como o port de
	 * região devolve; a comparação é no banco e é exata, para o índice não ser ignorado.</p>
	 */
	List<NetworkTask> findOnEvacuatedRegions(Collection<String> regions, Instant now, int limit);

	/** Quantas tarefas estão presas a regiões evacuadas — o número do painel. */
	long countOnEvacuatedRegions(Collection<String> regions, Instant now);

	/**
	 * Trabalho concluído por nó — a contribuição que a interface do participante mostra.
	 *
	 * <p>Conta o que <b>acabou</b> ({@code DONE}): tarefa designada não é contribuição, é promessa;
	 * falha e cancelamento não somam. Uma consulta com {@code IN} para a lista inteira de nós, não
	 * uma por nó — a tela lista até 200. {@code idx_network_tasks_node (assigned_node_id, status)}
	 * já responde a esta pergunta.</p>
	 *
	 * @return contagem por id de nó; nó sem tarefa concluída simplesmente não vem no mapa
	 */
	Map<String, Long> countDoneByNode(Collection<String> nodeIds);

	/** Falhas definitivas ({@code FAILED} e {@code DEAD}) por nó. Nó sem falha não aparece. */
	Map<String, Long> countFailedByNode(Collection<String> nodeIds);

	/**
	 * Designa a tarefa a um nó, subindo a tentativa. Condicional: só muda se a tarefa ainda estiver
	 * PENDING e a tentativa esperada for a atual.
	 *
	 * @return 1 quando esta rodada designou; 0 quando outra chegou primeiro
	 */
	int claim(String id, String nodeId, int expectedAttempt, Instant claimExpiresAt, Instant now);

	/** Conclui a tarefa. Condicional por tentativa: resultado de tentativa antiga não conclui. */
	int complete(String id, int attempt, String output, Instant now);

	/** Marca falha definitiva (erro não retentável). */
	int fail(String id, int attempt, String error, Instant now);

	/** Devolve à fila para nova tentativa, com o próximo instante calculado pelo chamador. */
	int requeue(String id, int attempt, String error, Instant nextAttemptAt, Instant now);

	/**
	 * Tarefas que voltaram à fila nesta rodada: {@code attempt >= 1} e ainda abertas (§8.2,
	 * "retentativas"). O {@code attempt} conta <b>entregas</b> — o claim incrementa e a devolução não —
	 * então recém-criada é 0 e devolvida é pelo menos 1.
	 */
	long countRetried();

	/** Esgota a tarefa: vira DEAD (DLQ) com o último erro. */
	int kill(String id, int attempt, String error, Instant now);

	/** Cancela por decisão administrativa. */
	int cancel(String id, String actorId, Instant now);

	long countByStatus(TaskStatus status);

	/**
	 * Quantas tarefas de um tipo estão pendentes. O agregado ({@link #countByStatus}) diz que há fila;
	 * esta pergunta diz de que tipo ela é — e é o que permite ao painel nomear o trabalho que ninguém
	 * consegue pegar ("3 tarefas ASYNC_JOB e nenhum nó capaz").
	 */
	long countPendingByType(String type);

	/**
	 * Quantas tarefas de cada tipo estão em cada estado (brief §8.2, "DLQ por fila").
	 *
	 * <p>Uma consulta agrupada, não uma contagem por tipo: o painel pede o quadro inteiro de uma vez, e
	 * nove tipos × sete estados seriam 63 idas ao banco a cada abertura da tela. Tipo ou estado sem
	 * tarefa não aparece — quem lê decide que ausência é zero, e a porta não inventa linha.</p>
	 */
	List<QueueCount> countByQueueAndStatus();

	/** Uma célula do quadro: tipo (fila), estado e quantas tarefas. */
	record QueueCount(TaskType taskType, TaskStatus status, long tasks) {
	}

	/**
	 * Pendentes agrupadas por tipo e classe de dado: o insumo da capacidade efetiva. Tipo e classe
	 * juntos porque um nó pode executar o tipo e não aceitar a classe (dado sensível só fica em nó
	 * próprio), e a fila presa nessa combinação precisa aparecer como sem vaga.
	 */
	List<TypeClassCount> countPendingByTypeAndClass();

	/** Uma célula da fila pendente: tipo, classe de dado e quantas tarefas esperam. */
	record TypeClassCount(TaskType taskType, DataClass dataClass, long tasks) {
	}

	/** Tarefas terminais recentes, para o painel mostrar a DLQ e o histórico. */
	List<NetworkTask> listRecent(int limit);
}
