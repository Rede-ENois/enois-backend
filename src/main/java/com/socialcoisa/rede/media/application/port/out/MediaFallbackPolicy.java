package com.socialcoisa.rede.media.application.port.out;

import java.time.Duration;

/**
 * Regra de negocio: um objeto de midia pode ir para o fallback publico (GitHub)?
 *
 * <p>E a barreira TECNICA entre publico e privado. O fallback so aceita imagens publicas de
 * conteudo publicado (post, perfil, comunidade, figurinha); qualquer objeto cuja URL ou conteudo
 * dependa de autorizacao — anexo de conversa privada, captura de denuncia, pagina de PDF em
 * analise, qualquer coisa sem purpose publico conhecido — e recusado aqui, antes de qualquer
 * chamada ao GitHub. O chamador nunca decide isso sozinho pelo formato da URL.</p>
 */
public interface MediaFallbackPolicy {

	/** Resultado da classificacao: elegivel ou nao, com motivo tecnico para o log. */
	record Verdict(boolean eligible, String reason) {
		public static Verdict allowed(String why) {
			return new Verdict(true, why);
		}

		public static Verdict denied(String why) {
			return new Verdict(false, why);
		}
	}

	/**
	 * @param purpose    proposito declarado do upload
	 * @param objectKey  chave do objeto no storage
	 * @param mimeType   tipo real (apos sanitizacao)
	 * @param bytes      tamanho do objeto a gravar
	 */
	Verdict classify(String purpose, String objectKey, String mimeType, long bytes);

	/** Tempo maximo que a rota publica espera a B7 antes de disparar o fallback. */
	Duration primaryLatencyLimit(String mimeType);

	/** Fallback habilitado por configuracao (variavel de ambiente) e com credencial valida. */
	boolean available();
}
