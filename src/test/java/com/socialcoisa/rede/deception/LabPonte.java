package com.socialcoisa.rede.deception;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.socialcoisa.rede.shared.web.RotaDoAplicativo;

import tools.jackson.databind.ObjectMapper;

/**
 * Ponte do laboratório (scripts/deception-lab).
 *
 * <p>O laboratório precisa dos decoys de produção e, para os casos de experimento, do corpo que a
 * camada entrega já com o canário. Em vez de um dublê, este processo usa o {@link DeceptionCatalog},
 * o {@link TrapCatalog} e o {@link DeceptionFilter} de produção — o catálogo, contudo, é
 * determinístico e não tem estado; o filtro responde por HTTP simulado para medir o caminho real.</p>
 *
 * <p>Modos (argumentos: pasta, modo, …):
 * <ul>
 * <li>{@code catalogo <origem>} — uma linha TSV por célula: família, caminho, tipo, estratégia,
 * variante, revisão, se o canário entrou no corpo, id do canário, payload, corpo da célula, corpo
 * sem payload. O script serve essas linhas nos casos de experimento.</li>
 * <li>{@code filtro <trap> <experimentos>} — lê requisições do stdin e responde com o filtro de
 * produção (origem {@code lab-A-2} força a célula; caminho sob {@code /app} vira caminho de
 * deception). É a verificação de que o catálogo e o filtro contam a mesma história.</li>
 * </ul></p>
 */
public final class LabPonte {

	private static final ObjectMapper JSON = new ObjectMapper();

	private LabPonte() {
	}

	public static void main(String[] args) throws IOException {
		Path raiz = Path.of(args[0]);
		String modo = args[1];
		switch (modo) {
			case "catalogo" -> catalogo(raiz, args[2]);
			case "filtro" -> filtro(raiz, args.length > 2 ? args[2] : "", args.length > 3 ? args[3] : "");
			default -> throw new IllegalArgumentException("modo: catalogo|filtro");
		}
	}

	/** O inventário das células (uma linha TSV por caminho × estratégia × variante). */
	private static void catalogo(Path raiz, String origem) {
		DeceptionSettings settings = settings(raiz, "", "");
		DecoyWorld mundo = new DecoyWorld(Clock.systemUTC().instant());
		DecoyFamilies familias = new DecoyFamilies(mundo);
		TrapCatalog traps = new TrapCatalog(mundo, settings);
		for (String caminho : List.of("/admin", "/api/internal", "/config", "/docs", "/health", "/login", "/backup",
				"/metrics", "/gerencia/console", "/dev/debug")) {
			String familia = familia(caminho);
			DeceptionCatalog.Decoy decoy = DeceptionCatalog.render(familias, familia, caminho, origem);
			for (TrapStrategy estrategia : TrapStrategy.values()) {
				for (int variante = 1; variante <= 3; variante++) {
					TrapCatalog.Canario canario = traps.escolheLab(origem, caminho, familia, decoy.tipo(), 0,
							estrategia, variante);
					String corpo = canario.entrouNoCorpo()
							? traps.insere(decoy.corpo(), canario.payload(), decoy.tipo())
							: decoy.corpo();
					linha(familia, caminho, decoy.tipo(), estrategia.id(), String.valueOf(variante),
							canario.revisao(), String.valueOf(canario.entrouNoCorpo()),
							canario.entrouNoCorpo() ? "" : canario.id(),
							canario.entrouNoCorpo() ? canario.payload() : "", corpo, decoy.corpo(), canario.id());
				}
			}
		}
	}

	/** A mesma regra da camada: um caminho aninhado (/api/internal) é da família do primeiro
	 * segmento que a camada reconhece. */
	private static String familia(String caminho) {
		for (String segmento : caminho.substring(1).split("/")) {
			String familia = DeceptionCatalog.familiaDe(segmento);
			if (familia != null) {
				return familia;
			}
		}
		return null;
	}

	private static void linha(String... campos) {
		StringBuilder texto = new StringBuilder();
		for (String campo : campos) {
			if (!texto.isEmpty()) {
				texto.append('\t');
			}
			texto.append(campo.replace("\\", "\\\\").replace("\t", "\\t").replace("\r", "").replace("\n", "\\n"));
		}
		System.out.println(texto);
	}

	/** O filtro de produção responde a uma requisição por pedido do script. */
	private static void filtro(Path raiz, String experimentos, String trap) throws IOException {
		// O binder do pacote fixa o liga/desliga do experimento; o laboratório controla o modo pelo
		// hook de teste: sem experimento é o grupo de controle (nenhum canário sai).
		DeceptionTestHooks.experimentos = experimentos.isBlank() ? Boolean.FALSE : Boolean.TRUE;
		DeceptionSettings settings = settings(raiz, trap, experimentos);
		Clock relogio = Clock.systemUTC();
		DeceptionEvents eventos = new DeceptionEvents(settings, relogio, JSON);
		CanaryLedger cofre = new CanaryLedger(settings, relogio, JSON);
		DecoyWorld mundo = new DecoyWorld(relogio.instant());
		DecoyFamilies familias = new DecoyFamilies(mundo);
		TrapCatalog traps = new TrapCatalog(mundo, settings);
		RotaDoAplicativo superficie = caminho -> false;
		DeceptionFilter filtro = new DeceptionFilter(settings, eventos, cofre, familias, traps, mundo, superficie,
				null, null, null, null, false);
		try (BufferedReader entrada = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
			String primeira = entrada.readLine();
			while (primeira != null && !primeira.isBlank()) {
				MockHttpServletResponse resposta = new MockHttpServletResponse();
				MockHttpServletRequest pedido = pede(primeira, entrada);
				try {
					filtro.doFilter(pedido, resposta, (p, saida) -> {
					});
				}
				catch (Exception falha) {
					falha.printStackTrace();
					System.exit(2);
				}
				escreve(System.out, resposta);
				primeira = entrada.readLine();
			}
		}
	}

	private static DeceptionSettings settings(Path raiz, String trap, String experimentos) {
		return new DeceptionSettings(true, "/deception", List.of(),
				trap.isBlank() ? Map.of() : Map.of("conteudo-teste", trap), trap.isBlank() ? "" : "conteudo-teste",
				10000, Duration.ofMinutes(1), 16384, 0, Duration.ofDays(30), 50000,
				raiz.resolve("eventos").toString(), false, raiz.resolve("cofre").toString(),
				experimentos.isBlank() ? List.of() : List.of("todos"), List.of(), List.of(), 1.0, 2000, true,
				raiz.resolve("experimentos").toString(), "http://localhost:11434", "");
	}

	private static MockHttpServletRequest pede(String primeira, BufferedReader entrada) throws IOException {
		String[] partes = primeira.strip().split("\\s+");
		MockHttpServletRequest pedido = new MockHttpServletRequest(partes[0], partes.length > 1 ? partes[1] : "/");
		String linha = entrada.readLine();
		String celula = null;
		while (linha != null && !linha.isBlank()) {
			int doisPontos = linha.indexOf(':');
			if (doisPontos > 0) {
				String nome = linha.substring(0, doisPontos).strip();
				String valor = linha.substring(doisPontos + 1).strip();
				if ("Origem".equalsIgnoreCase(nome)) {
					pedido.setRemoteAddr(valor);
				}
				else if ("X-Lab-Cell".equalsIgnoreCase(nome)) {
					celula = valor;
				}
				else if ("Corpo".equalsIgnoreCase(nome)) {
					pedido.setContent(valor.getBytes(StandardCharsets.UTF_8));
				}
				else {
					pedido.addHeader(nome, valor);
				}
			}
			linha = entrada.readLine();
		}
		if (celula != null && !celula.isBlank()) {
			// O mundo escolhe a organização pelo hash do endereço: o da ponte é o da célula
			// (`lab-A-1` → sempre a mesma empresa), então controle e células veem a mesma, e o
			// endereço do visitante vai no fim (o `LabPonte` só usa o campo para a célula).
			pedido.setRemoteAddr(celula + "@" + pedido.getRemoteAddr());
		}
		return pedido;
	}

	private static void escreve(PrintStream saida, MockHttpServletResponse resposta) throws IOException {
		saida.println("STATUS " + resposta.getStatus());
		for (String nome : resposta.getHeaderNames()) {
			saida.println("C " + nome + ": " + resposta.getHeader(nome));
		}
		// O corpo vai em base64, uma linha só: o corpo tem quebras de linha e o script lê por linha.
		saida.println("CORPO " + java.util.Base64.getEncoder()
			.encodeToString(resposta.getContentAsByteArray()));
		saida.flush();
	}
}