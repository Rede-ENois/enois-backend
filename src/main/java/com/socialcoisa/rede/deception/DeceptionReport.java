package com.socialcoisa.rede.deception;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.socialcoisa.rede.deception.DeceptionEvents.Evento;

/**
 * O relatório de uma origem: a linha do tempo dos eventos dela, o que classificar de forma
 * probabilística e a conferência de integridade da cadeia de hashes.
 *
 * <p>É insumo para revisão humana — e só. O relatório não conclui que houve crime nem que o
 * autor é esta ou aquela pessoa: o máximo que ele afirma é "acesso automatizado provável" com o
 * nível de confiança e as evidências que o sustentam. Encaminhar às autoridades é decisão humana,
 * fora do aplicativo.</p>
 */
@Service
public class DeceptionReport {

	/** O relatório de uma origem, ou null quando ela não aparece nos eventos. */
	public Map<String, Object> paraOrigem(String origem, DeceptionEvents eventos) {
		List<Evento> linha = eventos.porOrigem(origem);
		if (linha.isEmpty()) {
			return null;
		}
		List<Map<String, Object>> eventosJson = new ArrayList<>();
		int automatizados = 0;
		boolean contraPayload = false;
		Map<String, Integer> decoys = new LinkedHashMap<>();
		for (Evento evento : linha) {
			eventosJson.add(paraJson(evento));

			if (evento.automatizado()) {
				automatizados++;
			}
			contraPayload |= evento.tentativaContraPayload();
			decoys.merge(evento.decoy() == null ? "nenhum" : evento.decoy(), 1, Integer::sum);
		}
		float fracaoAutomatizada = (float) automatizados / linha.size();
		String classificacao;
		float confianca;
		if (contraPayload && fracaoAutomatizada >= 0.5f) {
			classificacao = "acesso_automatizado_provavel";
			confianca = Math.min(0.9f, 0.5f + fracaoAutomatizada / 2f);
		}
		else if (decoys.size() >= 3 && fracaoAutomatizada >= 0.5f) {
			classificacao = "varredura_provavel";
			confianca = Math.min(0.85f, 0.4f + fracaoAutomatizada / 2f);
		}
		else {
			classificacao = "indeterminado";
			confianca = 0.2f;
		}
		List<String> evidencias = new ArrayList<>();
		evidencias.add(decoys.size() + " decoy(s) distintos acessados");
		evidencias.add(automatizados + " evento(s) com User-Agent de ferramenta");
		if (contraPayload) {
			evidencias.add("corpo de interação posterior repetiu o identificador do payload apresentado");
		}
		evidencias.add("origem observada: " + origem + " (pode ser NAT/proxy de terceiros)");
		evidencias.add("interação com decoy isolada não comprova autoria de crime");

		Map<String, Object> relatorio = new LinkedHashMap<>();
		relatorio.put("origem", origem);
		relatorio.put("geradoEm", Instant.now().toString());
		relatorio.put("primeiroEvento", linha.get(0).at().toString());
		relatorio.put("ultimoEvento", linha.get(linha.size() - 1).at().toString());
		relatorio.put("classificacao", classificacao);
		relatorio.put("confianca", confianca);
		relatorio.put("evidencias", evidencias);
		relatorio.put("decoys", decoys);
		relatorio.put("integridade", integridade(eventos.porOrigem(origem)));
		relatorio.put("eventos", eventosJson);
		return relatorio;
	}

	private static Map<String, Object> paraJson(Evento evento) {
		Map<String, Object> json = new LinkedHashMap<>();
		json.put("id", evento.id());
		json.put("at", evento.at().toString());
		json.put("metodo", evento.metodo());
		json.put("caminho", evento.caminho());
		json.put("decoy", evento.decoy());
		json.put("familia", evento.familia());
		json.put("corpo", evento.corpo());
		json.put("tentativaContraPayload", evento.tentativaContraPayload());
		json.put("automatizado", evento.automatizado());
		json.put("sequencia", evento.sequencia());
		json.put("userAgent", evento.userAgent());
		json.put("hash", evento.hash());
		return json;
	}

	private static Map<String, Object> integridade(List<Evento> eventos) {
		int quebrado = DeceptionEvents.primeiraDivergencia(eventos);
		Map<String, Object> integridade = new LinkedHashMap<>();
		integridade.put("eventos", eventos.size());
		integridade.put("cadeiaValida", quebrado < 0);
		integridade.put("primeiraDivergencia", quebrado);
		integridade.put("hashFinal", eventos.isEmpty() ? "" : eventos.get(eventos.size() - 1).hash());
		return integridade;
	}

	/** Hash do próprio relatório (para quem arquiva a evidência fora do servidor). */
	public static String hashDoRelatorio(Map<String, Object> relatorio) {
		String texto = String.join("|", List.of(String.valueOf(relatorio.get("origem")),
			String.valueOf(relatorio.get("primeiroEvento")), String.valueOf(relatorio.get("ultimoEvento")),
			String.valueOf(relatorio.get("classificacao")), String.valueOf(relatorio.get("confianca")),
			String.valueOf(relatorio.get("integridade"))));
		try {
			return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
				.digest(texto.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		}
		catch (java.security.NoSuchAlgorithmException semSha) {
			return "indisponivel_" + Math.abs(texto.hashCode());
		}
	}

	/** Métodos das rotas que exibem o relatório: só GET, e o painel é de admin. */
	public static boolean metodoDeLeitura(String metodo) {
		return "GET".equals(metodo.toUpperCase(Locale.ROOT));
	}
}