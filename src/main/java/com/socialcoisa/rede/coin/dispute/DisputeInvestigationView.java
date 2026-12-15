package com.socialcoisa.rede.coin.dispute;

import java.util.List;

/**
 * O retrato de UMA contestação para o admin decidir com contexto: os dois lados, a transferência
 * original, saldos (snapshot e reconstruído pelo ledger), a denúncia que a contestação abriu, as
 * contestações anteriores de cada lado e se a reversão é possível agora.
 *
 * <p>É só leitura e só dados objetivos. "Inconsistências" aqui são FATOS cruzados (ex.: o espelho
 * de reversão existe sem a decisão, o saldo reconstruído difere do snapshot, a devolução falharia
 * por falta de saldo), não veredito: ausência de evidência não é evidência de fraude.</p>
 */
public record DisputeInvestigationView(
		String id,
		String state,
		String entryRef,
		long amount,
		String reason,
		String description,
		String createdAt,
		String reviewNote,
		String reviewedBy,
		String reviewedAt,
		Party sender,
		Party receiver,
		Transfer transfer,
		ReportInfo report,
		List<DisputeSummary> senderDisputes,
		List<DisputeSummary> receiverDisputes,
		Reversal reversal,
		List<String> inconsistencies) {

	/** Um lado da disputa: identidade, estado de sanção, saldo (snapshot e ledger) e histórico. */
	public record Party(String id, String username, String name, boolean restricted, boolean hasWallet,
			long balanceSnapshot, long balanceLedger, int activeSanctions, int contestationsOpened,
			int contestationsReceived, int contestationsUpheld, int contestationsRejected,
			int contestationsPending) {
	}

	/** A transferência como está no ledger: transferido, recebido, taxa, reversão e recado. */
	public record Transfer(String refId, long senderAmount, long receiverAmount, String message, long fee,
			boolean feeExempt, boolean feeReturned, boolean alreadyReversed, String originalAt) {
	}

	/** A denúncia que a contestação abriu (é por ela que o receptor é restringido no deferir). */
	public record ReportInfo(String id, String reason, String status, String createdAt) {
	}

	public record DisputeSummary(String id, String state, long amount, String reason, String createdAt) {
	}

	/** O que o "procede" faria: a checagem de `reverseTransfer` (saldo do receptor ≥ valor). */
	public record Reversal(boolean possible, long amount, boolean frozen, long receiverBalance,
			long receiverBalanceLedger, long feeToReturn) {
	}
}
