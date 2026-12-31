package com.socialcoisa.rede.feed.application.port.in;

/** Correção do assunto de uma publicação pela moderação (denúncia de categoria errada). */
public interface ModeratePostTopicUseCase {

	Result changeTopic(Command command);

	record Command(String postId, String topic, String moderatorId) {
	}

	record Result(String postId, String topic) {
	}
}
