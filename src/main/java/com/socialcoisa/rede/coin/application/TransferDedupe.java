package com.socialcoisa.rede.coin.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.socialcoisa.rede.coin.domain.CoinEntry;

/**
 * O mesmo Pix repetido em poucos segundos é UM Pix.
 *
 * O duplo clique (e o retry automático depois de um timeout) mandava duas transferências
 * idênticas com chaves de idempotência diferentes — a chave nasce por requisição, então a
 * idempotência por chave não pega esse caso. Aqui a chave é o CONTEÚDO: mesma conta, mesmo
 * destino, mesmo valor e mesmo recado dentro da janela devolvem a entrada da primeira.
 *
 * A janela é curta de propósito (padrão 10s) e vive no pod, como os outros limitadores do
 * projeto: quem quiser mandar o MESMO valor de novo de verdade espera a janela passar.
 */
@Component
public class TransferDedupe {

	private static final int MAX_KEYS = 50_000;

	private final Map<String, Repetida> recentes = new ConcurrentHashMap<>();
	private final Clock clock;
	private final Duration janela;

	public TransferDedupe(Clock clock, @Value("${rede.coin.transfer-dedupe-seconds:10}") long seconds) {
		this.clock = clock;
		this.janela = Duration.ofSeconds(Math.max(0, Math.min(seconds, 300)));
	}

	/** A entrada da transferência idêntica ainda dentro da janela (ou null). */
	public CoinEntry recent(String fromAccountId, String toUserId, long amount, String message) {
		if (janela.isZero()) {
			return null;
		}
		Instant agora = clock.instant();
		String key = key(fromAccountId, toUserId, amount, message);
		Repetida repetida = recentes.get(key);
		if (repetida == null) {
			return null;
		}
		if (repetida.expiresAt().isBefore(agora)) {
			recentes.remove(key);
			return null;
		}
		return repetida.entry();
	}

	/**
	 * Reserva a chave ANTES do ledger. Dois pedidos idênticos simultâneos (duplo clique, retry
	 * depois de timeout) passam pelo {@link #recent} juntos e só um chega ao ledger: o segundo
	 * falha aqui, mesmo que o primeiro ainda não tenha terminado. Devolve false quando outro
	 * pedido idêntico já está em andamento.
	 */
	public boolean claim(String fromAccountId, String toUserId, long amount, String message) {
		if (janela.isZero()) {
			return true;
		}
		Instant agora = clock.instant();
		String key = key(fromAccountId, toUserId, amount, message);
		Repetida claimed = new Repetida(null, agora.plus(janela));
		Repetida existing = recentes.putIfAbsent(key, claimed);
		if (existing == null) {
			return true;
		}
		if (existing.isStale(agora)) {
			return recentes.replace(key, existing, claimed);
		}
		return false;
	}

	/**
	 * Libera a reserva de um pedido que não chegou ao ledger (erro antes do commit).
	 *
	 * O {@code remove(chave, valor)} só apaga quando o valor é IGUAL: um {@code new Repetida(null,
	 * null)} nunca é igual à reserva gravada (ela tem o instante de expiração), então a chave ficava
	 * presa até a janela passar e o MESMO envio era recusado com 409 por 10 s por uma falha que já
	 * tinha sido desfeita. Aqui a reserva em andamento é apagada de fato; uma entrada já commitada
	 * (com a transferência) não é tocada.
	 */
	public void release(String fromAccountId, String toUserId, long amount, String message) {
		if (janela.isZero()) {
			return;
		}
		recentes.computeIfPresent(key(fromAccountId, toUserId, amount, message),
			(k, reserva) -> reserva.entry() == null ? null : reserva);
	}

	public void remember(String fromAccountId, String toUserId, long amount, String message, CoinEntry entry) {
		if (janela.isZero()) {
			return;
		}
		Instant agora = clock.instant();
		recentes.put(key(fromAccountId, toUserId, amount, message), new Repetida(entry, agora.plus(janela)));
		if (recentes.size() > MAX_KEYS) {
			recentes.entrySet().removeIf(e -> e.getValue().isStale(agora));
		}
	}

	private String key(String fromAccountId, String toUserId, long amount, String message) {
		return fromAccountId + "|" + toUserId + "|" + amount + "|" + (message == null ? "" : message.trim());
	}

	/** `entry` nulo = reserva em andamento (o retry não pode devolver uma entrada que ainda não existe). */
	private record Repetida(CoinEntry entry, Instant expiresAt) {

		boolean isStale(Instant agora) {
			return expiresAt.isBefore(agora);
		}
	}
}
