package com.socialcoisa.rede.feed.support;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.hibernate.resource.jdbc.spi.StatementInspector;

/**
 * Inspetor de SQL dos testes de leitura do feed: guarda, por thread, cada statement emitido entre
 * {@link #iniciar()} e {@link #encerrar()}. Fora dessa janela não coleta nada.
 */
public class SqlDoFeed implements StatementInspector {

	private final ThreadLocal<List<String>> consultas = new ThreadLocal<>();

	@Override
	public String inspect(String sql) {
		List<String> observadas = consultas.get();
		if (observadas != null) {
			observadas.add(sql);
		}
		return sql;
	}

	/** Abre a janela de coleta na thread atual. */
	public void iniciar() {
		consultas.set(new ArrayList<>());
	}

	/** Fecha a janela e devolve o SQL coletado, em ordem. */
	public List<String> encerrar() {
		List<String> resultado = List.copyOf(consultas.get());
		consultas.remove();
		return resultado;
	}

	/** O statement numa linha só: o Hibernate quebra as projeções em várias linhas. */
	public static String umaLinha(String statement) {
		return statement.replaceAll("\\s+", " ").strip();
	}

	/** Descrição curta de cada statement, para a mensagem de falha da asserção. */
	public static String resumo(List<String> sql) {
		return sql.stream()
			.map(SqlDoFeed::umaLinha)
			.map(statement -> statement.length() > 120 ? statement.substring(0, 120) + "…" : statement)
			.toList()
			.toString();
	}

	/** Quantos statements dão select na tabela dada (nome de tabela exato, sem confundir prefixos). */
	public static long consultasEm(List<String> sql, String tabela) {
		return sql.stream().filter(statement -> leDaTabela(umaLinha(statement), tabela)).count();
	}

	/**
	 * O statement lê a tabela dada? Compara o nome COMPLETO depois de cada "FROM ": "FROM POSTS "
	 * casa, "FROM POST_TAGS " não — a contagem não pode confundir uma tabela com outra que comece
	 * pelo mesmo prefixo (posts x post_tags x post_media x post_notes).
	 */
	static boolean leDaTabela(String statement, String tabela) {
		String maiusculas = statement.toUpperCase(Locale.ROOT);
		String nome = tabela.toUpperCase(Locale.ROOT);
		String marcador = "FROM ";
		int posicao = maiusculas.indexOf(marcador);
		while (posicao >= 0) {
			int inicio = posicao + marcador.length();
			if (maiusculas.startsWith(nome + " ", inicio)) {
				return true;
			}
			posicao = maiusculas.indexOf(marcador, posicao + 1);
		}
		return false;
	}
}