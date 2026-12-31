package com.socialcoisa.rede.coin.domain;

import java.time.Instant;

/** Lançamento do ledger: append-only, com hash encadeado ao anterior da MESMA conta. */
public record CoinEntry(String id, String accountId, long amount, Kind kind, String refId, String message,
		String idempotencyKey, String prevHash, String hash, Instant createdAt, EmissionSource source) {

	public enum Kind {
		AIRDROP, GENESIS_TREASURY, TRANSFER_OUT, TRANSFER_IN, REWARD, PURCHASE, SALE, REFUND, ADJUSTMENT, ESCROW_OUT, ESCROW_HOLD, ESCROW_RELEASE, ESCROW_IN, REFUND_IN, FEE_IN, REVERSAL_OUT, REVERSAL_IN, RESERVE_IN, RESERVE_OUT, FEE_OUT,
		/** Faíscas compradas com Pix: o crédito na conta da pessoa (o débito espelho sai do cofre). */
		SPARK_PURCHASE,
		/** Perda em brincadeira: débito na conta da pessoa; o espelho devolve o valor ao cofre. */
		GAME_LOSS
	}

	public static CoinEntry create(String id, String accountId, long amount, Kind kind, String refId, String message,
			String idempotencyKey, String prevHash, String hash, Instant createdAt) {
		return new CoinEntry(id, accountId, amount, kind, refId, message, idempotencyKey, prevHash, hash, createdAt,
			null);
	}

	/** A origem da emissão (null para lançamentos anteriores a V396 e para os que não emitem). */
	public CoinEntry withSource(EmissionSource source) {
		return new CoinEntry(id, accountId, amount, kind, refId, message, idempotencyKey, prevHash, hash, createdAt,
			source);
	}

	/** Origem declarada; para recompensas antigas, deduzida do prefixo do ref. */
	public EmissionSource emissionSource() {
		if (source != null) {
			return source;
		}
		return kind == Kind.REWARD ? EmissionSource.ofRewardRef(refId) : null;
	}

	/** Cópia com a mensagem decifrada (o hash NÃO muda: o ledger guarda a mensagem cifrada). */
	public CoinEntry withMessage(String novaMensagem) {
		return new CoinEntry(id, accountId, amount, kind, refId, novaMensagem, idempotencyKey, prevHash, hash,
			createdAt, source);
	}
}
