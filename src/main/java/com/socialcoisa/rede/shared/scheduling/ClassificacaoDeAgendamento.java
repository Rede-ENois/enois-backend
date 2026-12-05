package com.socialcoisa.rede.shared.scheduling;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.scheduling.config.ScheduledTask;

/**
 * A classificação concreta de uma tarefa pronta: método executado, folha de classe e pool.
 *
 * <p>Fica fora das listas ({@link PoolDeAgendamento}) por responsabilidade: ali está a política de
 * quem pertence a que pool; aqui está o que o executor por pool vai consultar.</p>
 */
public final class ClassificacaoDeAgendamento {

	/** O método executado, no padrão `pacote.Classe.metodo` que o agendador do Spring expõe. */
	private static final Pattern METODO_EXECUTADO =
		Pattern.compile("((?:[a-z]\\w*\\.)+[A-Z]\\w*(?:\\$\\w+)?)\\.(\\w+)");

	private ClassificacaoDeAgendamento() {
	}

	/** `com.x.modulo.Foo$Bar.fazer` → `Foo$Bar`; `run` (lambda) → vazio. */
	public static Optional<String> classeNoNome(String descricao) {
		if (descricao == null) {
			return Optional.empty();
		}
		Matcher matcher = METODO_EXECUTADO.matcher(descricao);
		if (!matcher.find()) {
			return Optional.empty();
		}
		String classe = matcher.group(1);
		int ponto = classe.lastIndexOf('.');
		return Optional.of(ponto < 0 ? classe : classe.substring(ponto + 1));
	}

	/** O pool de uma tarefa pronta. */
	public static String poolDe(ScheduledTask tarefa) {
		return poolDe(tarefa.getTask());
	}

	/**
	 * O pool do que a tarefa executa. O {@link ScheduledTask} só é construído pelo Spring (a
	 * partir do {@link org.springframework.scheduling.config.Task}), então este é o ponto que o
	 * executor por pool usa: recebe a tarefa pronta e decide a partir da descrição dela.
	 */
	public static String poolDe(org.springframework.scheduling.config.Task tarefa) {
		Optional<String> classe = classeNoNome(String.valueOf(tarefa));
		// Classe interna (`Foo$Bar`) conta no pool de `Foo`: o `$` não muda a criticidade.
		return classe.map(PoolDeAgendamento::poolDaClasseDeJob).orElse(PoolDeAgendamento.MANUTENCAO);
	}

	/** Mapa método `classe.metodo` → pool, para o log de boot e o teste de catálogo. */
	public static Map<String, String> porMetodo(java.util.Collection<ScheduledTask> tarefas) {
		Map<String, String> porMetodo = new HashMap<>();
		for (ScheduledTask tarefa : tarefas) {
			porMetodo.put(String.valueOf(tarefa.getTask()), poolDe(tarefa));
		}
		return porMetodo;
	}
}