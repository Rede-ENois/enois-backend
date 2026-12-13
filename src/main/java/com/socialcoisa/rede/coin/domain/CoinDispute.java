package com.socialcoisa.rede.coin.domain;

import java.time.Instant;

import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Contestação de transferência (golpe): OPEN/INVESTIGATING → (UPHELD = reversão | REJECTED = falsa).
 *
 * <p>INVESTIGATING é "aberta, alguém está olhando" — continua na fila (ninguém some da moderação),
 * mas diz quem pegou e desde quando. Não decide nada e não muda saldo.</p>
 */
public record CoinDispute(String id, String entryRef, String senderId, String receiverId, long amount,
		String reason, String description, State state, String reportId, String reviewNote, String reviewedBy,
		Instant reviewedAt, Instant createdAt, String investigatingBy, Instant investigatingSince) {

	public enum State {
		OPEN, INVESTIGATING, UPHELD, REJECTED
	}

	public static CoinDispute open(String id, String entryRef, String senderId, String receiverId, long amount,
			String reason, String description, String reportId, Instant now) {
		return new CoinDispute(id, entryRef, senderId, receiverId, amount, reason, description, State.OPEN, reportId,
			null, null, null, now, null, null);
	}

	/** Aberta ou em investigação: ainda cabe decisão. */
	public boolean pending() {
		return state == State.OPEN || state == State.INVESTIGATING;
	}

	public CoinDispute uphold(String reviewerId, String note, Instant now) {
		return new CoinDispute(id, entryRef, senderId, receiverId, amount, reason, description, State.UPHELD,
			reportId, note, reviewerId, now, createdAt, investigatingBy, investigatingSince);
	}

	public CoinDispute reject(String reviewerId, String note, Instant now) {
		return new CoinDispute(id, entryRef, senderId, receiverId, amount, reason, description, State.REJECTED,
			reportId, note, reviewerId, now, createdAt, investigatingBy, investigatingSince);
	}

	/** Marca "estou investigando": idempotente — pegar de novo só atualiza quem/o instante. */
	public CoinDispute investigate(String adminId, Instant now) {
		return new CoinDispute(id, entryRef, senderId, receiverId, amount, reason, description,
			State.INVESTIGATING, reportId, reviewNote, reviewedBy, reviewedAt, createdAt, adminId, now);
	}

	public static CoinDispute restore(String id, String entryRef, String senderId, String receiverId, long amount,
			String reason, String description, State state, String reportId, String reviewNote, String reviewedBy,
			Instant reviewedAt, Instant createdAt) {
		return restore(id, entryRef, senderId, receiverId, amount, reason, description, state, reportId, reviewNote,
			reviewedBy, reviewedAt, createdAt, null, null);
	}

	public static CoinDispute restore(String id, String entryRef, String senderId, String receiverId, long amount,
			String reason, String description, State state, String reportId, String reviewNote, String reviewedBy,
			Instant reviewedAt, Instant createdAt, String investigatingBy, Instant investigatingSince) {
		return new CoinDispute(id, entryRef, senderId, receiverId, amount, reason, description, state, reportId,
			reviewNote, reviewedBy, reviewedAt, createdAt, investigatingBy, investigatingSince);
	}

	/**
	 * Decisão FINAL: só uma contestação ainda pendente (OPEN/INVESTIGATING) pode ser deferida ou
	 * rejeitada. Sem esta trava, dois cliques em "deferir" (ou um deferir que chegou depois do
	 * rejeitar) revertiam a transferência duas vezes e aplicavam a sanção de novo.
	 */
	public CoinDispute requireOpen() {
		if (!pending()) {
			throw new ApiException(409, "DISPUTE_ALREADY_DECIDED",
				"Esta contestação já foi decidida (" + (state == State.UPHELD ? "deferida" : "rejeitada") + ").");
		}
		return this;
	}
}
