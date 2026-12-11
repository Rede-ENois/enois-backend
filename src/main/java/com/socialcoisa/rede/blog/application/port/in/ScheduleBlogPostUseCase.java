package com.socialcoisa.rede.blog.application.port.in;

import java.time.Instant;

import com.socialcoisa.rede.blog.domain.BlogPostFormat;

/**
 * O agendamento do blog, do lado da própria fila: o feed chama para conferir o post na marcação e
 * para publicar quando a hora chega. É o que mantém o post agendado fora do blog até lá — nada de
 * ponteiro no feed, aviso ou e-mail antes da hora.
 */
public interface ScheduleBlogPostUseCase {

	/**
	 * Mesmas regras da publicação direta, aplicadas agora para o erro aparecer no agendamento.
	 * Devolve o título já limpo, que é o que vai para a fila.
	 */
	String validate(String userId, String title, String body, BlogPostFormat format);

	/**
	 * Cria o blog se ainda não existir e publica de verdade, como o botão "Publicar" faria na hora
	 * marcada (quem chega depois do compromisso ainda vê o horário certo).
	 */
	void publishScheduled(String userId, String title, String body, BlogPostFormat format, boolean notify,
			Instant scheduledAt);
}
