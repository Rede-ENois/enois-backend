package com.socialcoisa.rede.network.adapters.in.web;

import com.socialcoisa.rede.network.domain.StorageObject;

import jakarta.servlet.http.HttpServletRequest;

import static com.socialcoisa.rede.network.adapters.in.web.S3GatewaySupport.s3Error;

/**
 * As condições de escrita e cópia contra o objeto que já está na chave.
 *
 * <p>Vive fora dos controllers porque o {@code PUT} simples e a cópia no servidor perguntam a mesma
 * coisa — "este ETag é o da versão que eu vi?" — e a régua tem de ser uma só: a comparação é com o
 * {@code sha256} confirmado, nunca com uma linha {@code PENDING} em curso.</p>
 */
final class S3ObjectDiagnostics {

	private S3ObjectDiagnostics() {
	}

	/**
	 * As condições do PUT contra o objeto que já está na chave (pode ser {@code null}).
	 *
	 * <p>{@code If-None-Match: *} é "só se não existir"; {@code If-Match} é "só se for esta versão".
	 * As de data não são implementadas e respondem {@code 501} em vez de serem ignoradas, como as da
	 * cópia. Chave livre com {@code If-Match} não confere: não há versão para casar.</p>
	 */
	static void exigirPrecondicoesDoPut(HttpServletRequest request, StorageObject existente) {
		if (request.getHeader("If-Modified-Since") != null || request.getHeader("If-Unmodified-Since") != null) {
			throw s3Error(501, "NotImplemented",
				"As condicoes de data no PUT nao sao suportadas; use If-Match ou If-None-Match.");
		}
		String ifMatch = request.getHeader("If-Match");
		if (ifMatch != null && !ifMatch.isBlank()) {
			if (existente == null || !etagNaLista(ifMatch, existente)) {
				throw s3Error(412, "PreconditionFailed", "O objeto nao confere com If-Match.");
			}
		}
		String ifNoneMatch = request.getHeader("If-None-Match");
		if (ifNoneMatch != null && !ifNoneMatch.isBlank() && existente != null
				&& etagNaLista(ifNoneMatch, existente)) {
			throw s3Error(412, "PreconditionFailed", "A chave ja existe (If-None-Match).");
		}
	}

	/**
	 * As condições da origem da cópia. As de ETag são aplicadas; as de data são recusadas com
	 * {@code 501} em vez de ignoradas — aceitar o cabeçalho e copiar mesmo assim seria uma resposta
	 * que mente.
	 */
	static void exigirPrecondicoesDaCopia(HttpServletRequest request, StorageObject fonte) {
		if (request.getHeader("x-amz-copy-source-if-modified-since") != null
				|| request.getHeader("x-amz-copy-source-if-unmodified-since") != null) {
			throw s3Error(501, "NotImplemented",
				"As condicoes de data da copia nao sao suportadas; use if-match ou if-none-match.");
		}
		String ifMatch = request.getHeader("x-amz-copy-source-if-match");
		if (ifMatch != null && !etagNaLista(ifMatch, fonte)) {
			throw s3Error(412, "PreconditionFailed", "O ETag da origem nao confere com If-Match.");
		}
		String ifNoneMatch = request.getHeader("x-amz-copy-source-if-none-match");
		if (ifNoneMatch != null && etagNaLista(ifNoneMatch, fonte)) {
			throw s3Error(412, "PreconditionFailed", "O ETag da origem confere com If-None-Match.");
		}
	}

	/** O ETag do cabeçalho confere com o objeto? {@code *} casa com qualquer versão existente. */
	static boolean etagNaLista(String cabecalho, StorageObject fonte) {
		// `sha256` nulo é linha `PENDING` (gravação em curso) ou sem corpo: não é versão. Sem ETag,
		// só o asterisco casa — e ele casa porque a chave <b>existe</b>. Comparar o nulo com
		// `"null"` fazia o `If-Match` do ETag confirmado falhar por causa de um upload na vez.
		if (fonte.sha256() == null) {
			return "*".equals(cabecalho.trim());
		}
		String comAspas = "\"" + fonte.sha256() + "\"";
		for (String candidato : cabecalho.split(",")) {
			String valor = candidato.trim();
			if ("*".equals(valor) || comAspas.equals(valor) || fonte.sha256().equals(valor)) {
				return true;
			}
		}
		return false;
	}

}