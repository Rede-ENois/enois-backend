package com.socialcoisa.rede.media.application.port.out;

import java.util.List;
import java.util.Set;

/**
 * Página que já foi gravada no bucket e espera (ou já teve) a checagem de conteúdo.
 *
 * <p>Quem grava a página é o render do PDF; quem decide sobre ela é a moderação, pelo mesmo ledger
 * das demais imagens. Este port é a ponte entre os dois: a gravação e a varredura perguntam "o que
 * ainda não foi olhado?", o catálogo pergunta "as páginas desta mídia estão limpas?" e a barreira
 * pede a remoção do documento inteiro.</p>
 */
public interface MediaPageSets {

	/**
	 * Pede a checagem das páginas da mídia: só as que existem e ainda não foram olhadas. Fica numa
	 * fila; quem a esvazia é {@code analyseQueued}, fora da transação do render.
	 */
	void checkSoon(String mediaId);

	/** A mídia ainda está na fila: pedida por {@code checkSoon} e não analisada. */
	boolean waiting(String mediaId);

	/**
	 * O render da mídia ainda está gravando: nada mais vai chegar para ela. Falso é amostra, não
	 * garantia — o render pode começar entre a leitura do pedido e a pergunta. Serve para não mandar
	 * analisar a passada seguinte.
	 */
	boolean renderInProgress(String mediaId);

	/**
	 * Mídias desta leva que alguma análise encerrada já decidiu. Vazio é amostra, não garantia: um
	 * render tardio pode pôr página nova e a próxima leva a pega. Serve para não reabrir, com render
	 * atrasado, um veredito que uma barreira já fechou.
	 */
	Set<String> settledSince(java.time.Instant notBefore);

	/** Tudo o que está na fila agora: o mesmo que {@link #waiting} para cada id, lido de uma vez. */
	Set<String> waitingNow();

	/**
	 * Manda analisar agora o que foi pedido por {@code checkSoon}. Chamado fora da transação do
	 * render: cada página custa um download e uma chamada de modelo. Devolve quantas mídias foram
	 * barradas nesta passada — a barreira pode cair aqui, antes de a varredura olhar o lote.
	 *
	 * <p>Quem já foi decidido desde {@code levaIniciadaEm} fica fora: render atrasado não reabre o
	 * documento. Pedido gravando sai da fila depois desta chamada — fazer a leva esperar o render
	 * custaria a documentos alheios a passada inteira, e o fim do desenho reposiciona o documento
	 * para a próxima. A decisão é reconferida logo antes de olhar, para o render que chega entre a
	 * filtragem e a checagem: a página dele é removida em vez de reabrir o documento.</p>
	 */
	int analyseQueued(java.time.Instant levaIniciadaEm);

	/**
	 * Ids das páginas desta mídia que ainda não têm veredito. Vazio quando não falta nada. Para mídia
	 * que não é PDF, a própria mídia.
	 */
	List<String> uncheckedOf(String mediaId);

	/**
	 * Pede a remoção do documento e das páginas dele depois de uma barreira: folha barrada
	 * contamina o documento inteiro. Quem apaga de fato é o cadastro de mídia com o worker que já
	 * existe; aqui só se pede, e é idempotente.
	 */
	void retire(String mediaId);
}
