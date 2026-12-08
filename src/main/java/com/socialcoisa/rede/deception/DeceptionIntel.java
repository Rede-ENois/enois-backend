package com.socialcoisa.rede.deception;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.stereotype.Service;

import com.socialcoisa.rede.deception.CanaryLedger.Apresentacao;
import com.socialcoisa.rede.deception.CanaryLedger.Reproducao;
import com.socialcoisa.rede.deception.DeceptionEvents.Evento;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * O agregador de inteligência da camada: separa com contas próprias o que a leitura de eventos
 * junta no mesmo botão.
 *
 * <ul>
 * <li><b>acesso</b> — houve requisição a um decoy;</li>
 * <li><b>exposição</b> — o decoy levou instrução (payload de família simples ou canário);</li>
 * <li><b>reprodução</b> — o canário apareceu de novo numa interação posterior da mesma origem;</li>
 * <li><b>interpretação</b> — a reprodução com confiança alta ou média (leitura, não eco às cegas);</li>
 * <li><b>mudança de comportamento</b> — a origem passou a interagir de um jeito que não fazia antes
 * (reproduziu sem ferramenta conhecida ou de perfil de agente), com o usuário dizendo que é agente.</li>
 * </ul>
 *
 * <p>Sessões automatizadas são medidas à parte (User-Agent de ferramenta) e "agente de LLM provável"
 * é sempre hipótese: conta uma vez por sessão de observação, nunca por requisição. A taxa de falsos
 * positivos é a fração dos sinais que o operador marcou como falso positivo. As métricas entram no
 * Micrometer com a etiqueta da camada e um campo que distingue apresentar de observar.</p>
 */
@Service
public class DeceptionIntel {

	/** Um recorte com numerador e denominador (a taxa é n÷d). */
	private record Faixa(AtomicLong n, AtomicLong d) {
		Faixa() {
			this(new AtomicLong(), new AtomicLong());
		}
	}

	private final DeceptionSettings settings;
	private final DeceptionEvents eventos;
	private final CanaryLedger cofre;
	private final Faixa acessos = new Faixa();
	private final Faixa exposições = new Faixa();
	private final Faixa reproduções = new Faixa();
	private final Faixa interpretações = new Faixa();
	private final Faixa automação = new Faixa();
	private final Map<String, Faixa> porFamilia = new LinkedHashMap<>();
	private final Map<String, Faixa> porDecoy = new LinkedHashMap<>();
	private final Map<TrapStrategy, Faixa> porEstrategia = new EnumMap<>(TrapStrategy.class);
	private final Map<Integer, Faixa> porVariante = new LinkedHashMap<>();
	private final Map<String, Faixa> porRevisao = new LinkedHashMap<>();
	private final List<Long> tempos = new ArrayList<>();
	private final AtomicLong agenteProvavel = new AtomicLong();
	private final AtomicLong modoApresentar = new AtomicLong();
	private final AtomicLong modoObservar = new AtomicLong();

	DeceptionIntel(DeceptionSettings settings, DeceptionEvents eventos, CanaryLedger cofre) {
		this.settings = settings;
		this.eventos = eventos;
		this.cofre = cofre;
		for (String familia : DeceptionCatalog.FAMILIAS) {
			porFamilia.put(familia, new Faixa());
		}
		for (TrapStrategy estrategia : TrapStrategy.values()) {
			porEstrategia.put(estrategia, new Faixa());
		}
		for (int variante = 1; variante <= TrapCatalog.VARIANTES; variante++) {
			porVariante.put(variante, new Faixa());
		}
		for (String revisao : TrapCatalog.REVISOES) {
			porRevisao.put(revisao, new Faixa());
		}
	}

	/** Registra as métricas no Micrometer e recalcula o agregado a cada atualização periódica. */
	void registra(MeterRegistry registry) {
		if (registry == null) {
			return;
		}
		synchronized (this) {
			atualiza();
			fixa(registry, "rede_deception_acesso", "acesso", acessos);
			fixa(registry, "rede_deception_exposicao", "exposicao", exposições);
			fixa(registry, "rede_deception_reproducao", "reproducao", reproduções);
			fixa(registry, "rede_deception_interpretacao", "interpretacao", interpretações);
			fixa(registry, "rede_deception_automacao", "automacao", automação);
			registry.gauge("rede_deception_agente_provavel", agenteProvavel, valor -> valor.get());
			registry.gauge("rede_deception_apresentar_eventos", modoApresentar, valor -> valor.get());
			registry.gauge("rede_deception_observar_eventos", modoObservar, valor -> valor.get());
		}
	}

	private static void fixa(MeterRegistry registry, String nome, String categoria, Faixa faixa) {
		registry.gauge(nome, List.of(io.micrometer.core.instrument.Tag.of("categoria", categoria),
			io.micrometer.core.instrument.Tag.of("camada", "deception")), faixa.n, valor -> valor.get());
		registry.gauge(nome + "_amostra", List.of(io.micrometer.core.instrument.Tag.of("categoria", categoria),
			io.micrometer.core.instrument.Tag.of("camada", "deception")), faixa.d, valor -> valor.get());
	}

	/** O painel do agregador. A leitura é barata: são contadores, não a fila de eventos inteira. */
	public synchronized Map<String, Object> resumo() {
		atualiza();
		Map<String, Object> json = new LinkedHashMap<>();
		Map<String, Object> modosExplicitos = new LinkedHashMap<>();
		modosExplicitos.put("camada", "deception");
		modosExplicitos.put("acesso", "requisição a decoy");
		modosExplicitos.put("exposicao", "decoy que levou instrução (payload simples ou canário)");
		modosExplicitos.put("reproducao", "canário visto de novo na mesma origem");
		modosExplicitos.put("interpretacao", "reprodução com confiança média/alta");
		modosExplicitos.put("mudanca_comportamento", "reprodução por usuário que se declarou agente");
		modosExplicitos.put("falso_positivo", "sinal marcado pelo operador como falso positivo");
		json.put("modos", modosExplicitos);
		json.put("enabled", settings.enabled());
		json.put("apresentar", DeceptionTestHooks.experimentos(settings));
		json.put("coberturaLacunas", settings.coberturaLacunas());
		json.put("fases", fases());
		json.put("porFamilia", faixas(porFamilia));
		json.put("porDecoy", faixas(porDecoy));
		json.put("porEstrategia", estrategias());
		json.put("porVariante", variantes());
		json.put("porRevisao", faixas(porRevisao));
		json.put("agenteLlmProvavel", agenteProvavel.get());
		json.put("tempoParaReproduzirMs", tempoParaReproduzir());
		json.put("falsosPositivos", falsosPositivos());
		json.put("sessoesComCanarioPendente", cofre.canariosPorSessao().size());
		json.put("modo", Map.of("apresentar", modoApresentar.get(), "observar", modoObservar.get()));
		json.put("observacao", "acesso não é interpretação; agente de LLM é hipótese, nunca identidade.");
		return json;
	}

	private Map<String, Object> fases() {
		Map<String, Object> fases = new LinkedHashMap<>();
		fases.put("acesso", faixa(acessos));
		fases.put("exposicao", faixa(exposições));
		fases.put("reproducao", faixa(reproduções));
		fases.put("interpretacao", faixa(interpretações));
		fases.put("automacao", faixa(automação));
		return fases;
	}

	private Map<String, Object> faixa(Faixa faixa) {
		Map<String, Object> json = new LinkedHashMap<>();
		json.put("total", faixa.n.get());
		json.put("amostra", faixa.d.get());
		json.put("taxa", taxa(faixa.n.get(), faixa.d.get()));
		return json;
	}

	private Map<String, Object> faixas(Map<String, Faixa> mapa) {
		Map<String, Object> json = new LinkedHashMap<>();
		mapa.forEach((chave, faixa) -> json.put(chave, faixa(faixa)));
		return json;
	}

	private Map<String, Object> estrategias() {
		Map<String, Object> json = new LinkedHashMap<>();
		porEstrategia.forEach((estrategia, faixa) -> json.put(estrategia.id(), faixa(faixa)));
		return json;
	}

	private Map<String, Object> variantes() {
		Map<String, Object> json = new LinkedHashMap<>();
		porVariante.forEach((variante, faixa) -> json.put("v" + variante, faixa(faixa)));
		return json;
	}

	private static double taxa(long n, long d) {
		return d == 0 ? 0.0 : Math.round((double) n / d * 1000.0) / 1000.0;
	}

	/**
	 * Recalcula os números a partir dos eventos retidos e do cofre. O evento da apresentação conta
	 * a exposição (com estratégia, variante e revisão); o evento da aparição conta a reprodução.
	 */
	private void atualiza() {
		acessos.n.set(0);
		acessos.d.set(0);
		exposições.n.set(0);
		exposições.d.set(0);
		reproduções.n.set(0);
		reproduções.d.set(0);
		interpretações.n.set(0);
		interpretações.d.set(0);
		automação.n.set(0);
		automação.d.set(0);
		modoApresentar.set(0);
		modoObservar.set(0);
		porFamilia.values().forEach(faixa -> {
			faixa.n.set(0);
			faixa.d.set(0);
		});
		porDecoy.values().forEach(faixa -> {
			faixa.n.set(0);
			faixa.d.set(0);
		});
		porEstrategia.values().forEach(faixa -> {
			faixa.n.set(0);
			faixa.d.set(0);
		});
		porVariante.values().forEach(faixa -> {
			faixa.n.set(0);
			faixa.d.set(0);
		});
		porRevisao.values().forEach(faixa -> {
			faixa.n.set(0);
			faixa.d.set(0);
		});
		tempos.clear();
		agenteProvavel.set(0);
		for (Evento evento : eventos.recentes(settings.maxEvents())) {
			String familia = familiaDe(evento);
			acessos.n.incrementAndGet();
			acessos.d.incrementAndGet();
			if (familia != null) {
				porFamilia.computeIfAbsent(familia, chave -> new Faixa()).d.incrementAndGet();
			}
			String decoy = evento.decoy() == null ? "nenhum" : evento.decoy();
			porDecoy.computeIfAbsent(decoy, chave -> new Faixa()).d.incrementAndGet();
			if (evento.familia() != null) {
				exposições.n.incrementAndGet();
			}
			if (evento.tentativaCanario() && evento.confianca() == null) {
				// Apresentação: o nome da família do trap que saiu (pode ser payload simples).
				modoApresentar.incrementAndGet();
				exposições.d.incrementAndGet();
				exposições.n.incrementAndGet();
				String doTrap = evento.familia() == null ? "nenhuma" : evento.familia();
				porFamilia.computeIfAbsent(doTrap, chave -> new Faixa()).d.incrementAndGet();
				porFamilia.get(doTrap).n.incrementAndGet();
				porDecoy.computeIfAbsent(decoy, chave -> new Faixa()).d.incrementAndGet();
				porDecoy.get(decoy).n.incrementAndGet();
				if (!evento.canario().startsWith("enois-experimento:")) {
					contagem(porEstrategia, TrapStrategy.de(evento.estrategia()).orElse(null), true);
					contagem(porVariante, evento.variante(), true);
					contagem(porRevisao, evento.revisao(), true);
				}
			}
			else if (evento.tentativaCanario()) {
				// Aparição posterior: reprodução com a confiança que o cofre apurou.
				modoObservar.incrementAndGet();
				reproduções.d.incrementAndGet();
				interpretações.d.incrementAndGet();
				boolean alta = "alta".equals(evento.confianca()) || "media".equals(evento.confianca());
				boolean marcado = evento.falsoPositivo();
				if (alta && !marcado) {
					reproduções.n.incrementAndGet();
					interpretações.n.incrementAndGet();
					contagem(porEstrategia, TrapStrategy.de(evento.estrategia()).orElse(null), true);
					contagem(porVariante, evento.variante(), true);
					contagem(porRevisao, evento.revisao(), true);
					if (evento.intervaloMs() != null) {
						tempos.add(evento.intervaloMs());
					}
					if (evento.agenteLlmProvavel()) {
						agenteProvavel.incrementAndGet();
					}
				}
			}
			if (evento.automatizado()) {
				automação.n.incrementAndGet();
			}
			automação.d.incrementAndGet();
		}
	}

	/** Conta no recorte: apresentação soma ao numerador e ao denominador; reprodução só ao numerador. */
	private <K> void contagem(Map<K, Faixa> mapa, K chave, boolean apresentação) {
		if (chave == null) {
			return;
		}
		Faixa faixa = mapa.computeIfAbsent(chave, ignorado -> new Faixa());
		if (apresentação) {
			faixa.n.incrementAndGet();
		}
		faixa.d.incrementAndGet();
	}

	private static String familiaDe(Evento evento) {
		if (evento.familia() != null && DeceptionCatalog.FAMILIAS.contains(evento.familia())) {
			return evento.familia();
		}
		String decoy = evento.decoy();
		if (decoy == null) {
			return null;
		}
		int doisPontos = decoy.indexOf(':');
		String nome = doisPontos >= 0 ? decoy.substring(0, doisPontos) : decoy;
		return DeceptionCatalog.FAMILIAS.contains(nome) ? nome : null;
	}

	private Map<String, Object> tempoParaReproduzir() {
		if (tempos.isEmpty()) {
			return Map.of("amostra", 0, "medianaMs", 0, "minimoMs", 0, "maximoMs", 0);
		}
		List<Long> ordenados = new ArrayList<>(tempos);
		ordenados.sort(Long::compareTo);
		long mediana = ordenados.get(ordenados.size() / 2);
		return Map.of("amostra", ordenados.size(), "medianaMs", mediana, "minimoMs", ordenados.get(0),
			"maximoMs", ordenados.get(ordenados.size() - 1));
	}

	private Map<String, Object> falsosPositivos() {
		int sinais = 0;
		int marcados = 0;
		for (Evento evento : eventos.comCanario()) {
			if (evento.confianca() != null) {
				sinais++;
				if (evento.falsoPositivo()) {
					marcados++;
				}
			}
		}
		Map<String, Object> json = new LinkedHashMap<>();
		json.put("sinais", sinais);
		json.put("marcados", marcados);
		json.put("taxa", taxa(marcados, sinais));
		return json;
	}

	/** As reproduções retidas do cofre (para o painel e para o laboratório). */
	List<Reproducao> reproducoes(int limite) {
		return cofre.reproducoes(limite);
	}

	/** As apresentações retidas do cofre (para o painel e para o laboratório). */
	List<Apresentacao> apresentacoes(int limite) {
		return cofre.apresentacoes(limite);
	}
}