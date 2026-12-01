package com.socialcoisa.rede.wrapped.application;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.socialcoisa.rede.wrapped.application.port.out.WrappedConta;
import com.socialcoisa.rede.wrapped.application.port.out.WrappedContasRepository;
import com.socialcoisa.rede.wrapped.application.port.out.WrappedFilaRepository;

/**
 * Constrói a fila do ano: lê todas as contas elegíveis, ordena pela credibilidade atual (desc),
 * desempata por data de criação (asc) e depois por id, e insere cada uma como PENDING com a posição
 * final. A credibilidade é a do momento da construção — o briefing proíbe recalculá-la a cada
 * iteração; ela também fica gravada em {@code prioridade} para auditoria.
 *
 * <p>A construção é idempotente por conta: a linha que já existe não é reinserida (a inserção é
 * condicional no banco), então rodar o construtor duas vezes não duplica nem reordena o que já
 * estava na fila.</p>
 */
@Component
public class WrappedFilaConstrutor {

	private static final Logger LOG = LoggerFactory.getLogger(WrappedFilaConstrutor.class);
	private static final int PAGINA = 500;

	private final WrappedContasRepository contas;
	private final WrappedFilaRepository fila;

	WrappedFilaConstrutor(WrappedContasRepository contas, WrappedFilaRepository fila) {
		this.contas = contas;
		this.fila = fila;
	}

	/**
	 * O passo de cada madrugada: só lê (e insere) quem ainda não tem linha no ano. A varredura
	 * completa custa uma leitura paginada de todas as contas; a madrugada só precisa das novas.
	 */
	public int construirPendentes(int ano, Instant agora) {
		List<WrappedConta> novas = new ArrayList<>();
		String depoisDe = null;
		while (true) {
			List<WrappedConta> pagina = contas.pagina(depoisDe, PAGINA);
			if (pagina.isEmpty()) {
				break;
			}
			for (WrappedConta conta : pagina) {
				if (!fila.existe(ano, conta.userId())) {
					novas.add(conta);
				}
			}
			depoisDe = pagina.get(pagina.size() - 1).userId();
		}
		if (novas.isEmpty()) {
			return 0;
		}
		ordenar(novas);
		// Entram DEPOIS de quem já está na fila: pedida e pendente antigas seguem na frente.
		long posicao = fila.ultimaPosicao(ano) + 1;
		for (WrappedConta conta : novas) {
			fila.inserirPendente(conta.userId(), ano, posicao++, conta.credibilidade(),
					WrappedAgregador.VERSAO_ALGORITMO, agora);
		}
		LOG.info("Fila do Énóis Wrapped {}: {} contas novas entraram", ano, novas.size());
		return novas.size();
	}

	/** Constrói (ou completa) a fila do ano; devolve quantas contas elegíveis foram lidas agora. */
	public int construir(int ano, Instant agora) {
		// Reconstruir é idempotente: a inserção só cria quem ainda NÃO tem linha no ano. Rodar de
		// novo (dia seguinte, retomada) não duplica, não reordena e não toca em quem já está na fila
		// ou concluída. Conta criada depois da primeira construção entra na seguinte.
		List<WrappedConta> elegiveis = new ArrayList<>();
		String depoisDe = null;
		while (true) {
			List<WrappedConta> pagina = contas.pagina(depoisDe, PAGINA);
			if (pagina.isEmpty()) {
				break;
			}
			elegiveis.addAll(pagina);
			depoisDe = pagina.get(pagina.size() - 1).userId();
		}
		ordenar(elegiveis);

		long posicao = 0;
		for (WrappedConta conta : elegiveis) {
			fila.inserirPendente(conta.userId(), ano, posicao++, conta.credibilidade(),
					WrappedAgregador.VERSAO_ALGORITMO, agora);
		}
		LOG.info("Fila do Énóis Wrapped {} construída: {} contas elegíveis", ano, elegiveis.size());
		return elegiveis.size();
	}

	/** Credibilidade atual (desc), depois data de criação (asc) e id — o briefing da ordem inicial. */
	private static void ordenar(List<WrappedConta> contas) {
		contas.sort(Comparator.comparingInt(WrappedConta::credibilidade).reversed()
				.thenComparing(WrappedConta::criadaEm, Comparator.nullsLast(Comparator.naturalOrder()))
				.thenComparing(WrappedConta::userId));
	}
}
