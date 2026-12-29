package com.socialcoisa.rede.shared.scheduling;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.Task;
import org.springframework.scheduling.support.ScheduledMethodRunnable;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.StringUtils;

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
	 * O pool declarado explicitamente no {@code @Scheduled(scheduler = ...)} da tarefa, quando o
	 * método de bean está acessível. Vazio para tarefas construídas à mão (testes) ou anotações
	 * ainda sem scheduler declarado.
	 */
	public static Optional<String> poolDeclarado(ScheduledTask tarefa) {
		return poolDeclarado(tarefa.getTask());
	}

	/** Versão sobre o {@link Task} cru, usada pelo classificador e pelo teste de arranque. */
	public static Optional<String> poolDeclarado(Task tarefa) {
		if (tarefa == null) {
			return Optional.empty();
		}
		Runnable executavel = desembrulhar(tarefa.getRunnable());
		if (executavel instanceof ScheduledMethodRunnable metodo) {
			Scheduled agendada = AnnotatedElementUtils.findMergedAnnotation(metodo.getMethod(), Scheduled.class);
			if (agendada != null && StringUtils.hasText(agendada.scheduler())) {
				return PoolDeAgendamento.poolDoAgendador(agendada.scheduler());
			}
		}
		return Optional.empty();
	}

	/**
	 * O Spring 7 embrulha o runnable do método num {@code Task$OutcomeTrackingRunnable}; desce
	 * pelos campos {@code runnable} até achar o {@link ScheduledMethodRunnable}.
	 */
	private static Runnable desembrulhar(Runnable runnable) {
		Runnable atual = runnable;
		for (int nivel = 0; atual != null && nivel < 4; nivel++) {
			if (atual instanceof ScheduledMethodRunnable) {
				return atual;
			}
			java.lang.reflect.Field campo = ReflectionUtils.findField(atual.getClass(), "runnable", Runnable.class);
			if (campo == null) {
				return atual;
			}
			ReflectionUtils.makeAccessible(campo);
			Object interno = ReflectionUtils.getField(campo, atual);
			if (!(interno instanceof Runnable proximo)) {
				return atual;
			}
			atual = proximo;
		}
		return atual;
	}

	/**
	 * O pool do que a tarefa executa. O {@link ScheduledTask} só é construído pelo Spring (a
	 * partir do {@link org.springframework.scheduling.config.Task}), então este é o ponto que o
	 * executor por pool usa: recebe a tarefa pronta e decide pelo scheduler declarado na anotação;
	 * quando não há anotação acessível, cai na classe do método executado.
	 */
	public static String poolDe(Task tarefa) {
		Optional<String> declarado = poolDeclarado(tarefa);
		if (declarado.isPresent()) {
			return declarado.get();
		}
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