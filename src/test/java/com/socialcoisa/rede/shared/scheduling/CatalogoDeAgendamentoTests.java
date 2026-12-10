package com.socialcoisa.rede.shared.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * O catálogo de {@link PoolDeAgendamento} é o retrato do código, e a contagem de decisão é a medida.
 *
 * <p>A visão de "tarefa registrada no contexto" depende de {@code @ConditionalOnProperty} por worker
 * e da ordem em que as classes carregam o contexto (já oscilou entre 72 e 74 num mesmo comando). Por
 * isso a prova determinística é sobre o código: cada {@code @Scheduled} de {@code src/main} tem pool,
 * a classe dele está no catálogo e a contagem por pool é exatamente a que o documento publica. É
 * essa lista que as etapas seguintes usam para mover um job de pool — número errado aqui faz o piso
 * mentir.</p>
 *
 * <p>O catálogo conta os métodos anotados, não as classes: um worker com quatro {@code @Scheduled}
 * são quatro jobs.</p>
 */
@Tag("critico")
class CatalogoDeAgendamentoTests {

	/** `@Scheduled(...)` como início de linha (com ou sem espaços): a anotação, não a menção. */
	private static final Pattern ANOTACAO = Pattern.compile("(?m)^\\s*@Scheduled\\(");

	/** O método agendado depois da anotação (a anotação pode ter argumentos em várias linhas). */
	private static final Pattern METODO = Pattern.compile("(?:void|int|long|boolean|String)\\s+(\\w+)\\s*\\(");

	@Test
	void o_codigo_tem_81_agendamentos_em_71_classes() throws IOException {
		List<Job> jobs = varrer();
		assertThat(jobs).as("métodos anotados em src/main").hasSize(81);
		assertThat(jobs.stream().map(Job::classe).distinct().count()).as("classes donas").isEqualTo(71);
	}

	@Test
	void toda_classe_dona_esta_no_catalogo_e_toda_anotacao_tem_pool() throws IOException {
		for (Job job : varrer()) {
			assertThat(PoolDeAgendamento.noCatalogo(job.classe()))
				.as("%s declara @Scheduled e precisa estar no catálogo", job.classe())
				.isTrue();
		}
	}

	@Test
	void o_catalogo_nao_lista_classe_sem_agendamento() throws IOException {
		List<String> classesNoCodigo = varrer().stream().map(Job::classe).distinct().toList();
		for (String pool : PoolDeAgendamento.pools()) {
			for (String classe : PoolDeAgendamento.classes(pool)) {
				assertThat(classesNoCodigo).as("%s listada em %s precisa ter @Scheduled", classe, pool).contains(classe);
			}
		}
	}

	@Test
	void a_contagem_por_pool_e_15_entrega_10_moderacao_e_56_manutencao() throws IOException {
		List<Job> jobs = varrer();
		long entrega = contar(jobs, PoolDeAgendamento.ENTREGA);
		long moderacao = contar(jobs, PoolDeAgendamento.MODERACAO);
		long manutencao = contar(jobs, PoolDeAgendamento.MANUTENCAO);
		// MonitoringService entra na entrega com os quatro @Scheduled dele; RbuScheduler,
		// RpaScheduler e DeceptionMetrics são manutenção.
		assertThat(entrega).isEqualTo(15);
		assertThat(moderacao).isEqualTo(10);
		assertThat(manutencao).as("o restante do catálogo de 81").isEqualTo(56);
		assertThat(entrega + moderacao + manutencao).isEqualTo(81);
	}

	@Test
	void a_classe_interna_de_um_job_conta_no_pool_da_classe_que_organiza() {
		// O agendador do Spring descobre `NodeUptimeService$RetentionWorker.run`; o catálogo lista a
		// classe que organiza o job, e o `$` não muda o pool. Sem o corte, a etapa seguinte o
		// mandaria calado para manutenção mesmo se fosse job de entrega.
		assertThat(PoolDeAgendamento.poolDaClasseDeJob("NodeUptimeService$RetentionWorker"))
			.isEqualTo(PoolDeAgendamento.MANUTENCAO);
		assertThat(PoolDeAgendamento.poolDaClasseDeJob("OutboxWorker$Agendador"))
			.isEqualTo(PoolDeAgendamento.ENTREGA);
		assertThat(PoolDeAgendamento.poolDaClasseDeJob("ReportAiTriageScheduler$Interno"))
			.isEqualTo(PoolDeAgendamento.MODERACAO);
		assertThat(PoolDeAgendamento.poolDaClasseDeJob("ClasseQueNaoExiste")).isEqualTo(PoolDeAgendamento.MANUTENCAO);
	}

	/** Quantos métodos agendados caem no pool pedido. */
	static long contar(List<Job> jobs, String pool) {
		return jobs.stream().filter(job -> pool.equals(PoolDeAgendamento.poolDaClasse(job.classe()))).count();
	}

	record Job(String classe, String metodo) {
	}

	private static List<Job> varrer() throws IOException {
		List<Job> jobs = new ArrayList<>();
		try (Stream<Path> arquivos = Files.walk(Path.of("src", "main", "java"))) {
			for (Path arquivo : arquivos.filter(caminho -> caminho.toString().endsWith(".java")).toList()) {
				String fonte = Files.readString(arquivo, StandardCharsets.UTF_8);
				String classe = arquivo.getFileName().toString().replace(".java", "");
				Matcher anotacao = ANOTACAO.matcher(fonte);
				while (anotacao.find()) {
					int fim = fimDaAnotacao(fonte, anotacao.end());
					Matcher metodo = METODO.matcher(fonte).region(fim, fonte.length());
					if (metodo.find()) {
						jobs.add(new Job(classe, metodo.group(1)));
					}
				}
			}
		}
		return List.copyOf(jobs);
	}

	/** Posição depois do `)` que fecha a anotação (contando parênteses aninhados). */
	private static int fimDaAnotacao(String fonte, int inicio) {
		int profundidade = 1;
		for (int i = inicio; i < fonte.length(); i++) {
			char c = fonte.charAt(i);
			if (c == '(') {
				profundidade++;
			}
			else if (c == ')') {
				profundidade--;
				if (profundidade == 0) {
					return i + 1;
				}
			}
		}
		return fonte.length();
	}
}