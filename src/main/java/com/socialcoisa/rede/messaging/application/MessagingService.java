package com.socialcoisa.rede.messaging.application;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.feed.domain.ReactionType;
import com.socialcoisa.rede.messaging.application.port.out.MessagingRepository;
import com.socialcoisa.rede.messaging.domain.Conversation;
import com.socialcoisa.rede.messaging.domain.ConversationContext;
import com.socialcoisa.rede.messaging.domain.ConversationParticipant;
import com.socialcoisa.rede.messaging.domain.Message;
import com.socialcoisa.rede.notifications.application.NotificationService;
import com.socialcoisa.rede.shared.security.BehavioralTimingGuard;
import com.socialcoisa.rede.shared.security.UserRateLimiter;
import com.socialcoisa.rede.shared.web.ApiException;

@Service
public class MessagingService {

	/**
	 * Janela do dedupe de duplo clique/retry. O comentario do codigo dizia 2 minutos e a janela
	 * eram 10 segundos: um retry de transporte que demorava mais que isso criava a mensagem
	 * de novo e notificava o destinatario duas vezes.
	 */
	private static final long DUPLICATE_WINDOW_SECONDS = 120;

	private final MessagingRepository repository;
	private final NotificationService notificationService;
	private final Clock clock;
	private final UserRateLimiter userRateLimiter;
	private final BehavioralTimingGuard behavioralTimingGuard;
	private final com.socialcoisa.rede.shared.age.AgeGate ageGate;
	private final com.socialcoisa.rede.shared.sanctions.SanctionGate sanctionGate;
	private final ConversationReachPolicy reach;
	private final com.socialcoisa.rede.corporate.application.CorporateProfileService corporateProfiles;
	private final com.socialcoisa.rede.coin.application.CoinService coins;
	private final org.springframework.context.ApplicationEventPublisher events;
	private final ConversationViewers viewers;
	/** Midias anexadas a conversa sao PRIVADAS: marcadas aqui para nunca irem ao fallback publico. */
	private final org.springframework.beans.factory.ObjectProvider<com.socialcoisa.rede.media.application.port.out.MediaAssetRepository> mediaAssets;

	public MessagingService(MessagingRepository repository, NotificationService notificationService, Clock clock,
			UserRateLimiter userRateLimiter, BehavioralTimingGuard behavioralTimingGuard,
			com.socialcoisa.rede.shared.age.AgeGate ageGate,
			com.socialcoisa.rede.shared.sanctions.SanctionGate sanctionGate, ConversationReachPolicy reach,
			com.socialcoisa.rede.corporate.application.CorporateProfileService corporateProfiles,
			com.socialcoisa.rede.coin.application.CoinService coins,
			org.springframework.context.ApplicationEventPublisher events, ConversationViewers viewers,
			org.springframework.beans.factory.ObjectProvider<com.socialcoisa.rede.media.application.port.out.MediaAssetRepository> mediaAssets) {
		this.mediaAssets = mediaAssets;
		this.viewers = viewers;
		this.coins = coins;
		this.events = events;
		this.repository = repository;
		this.notificationService = notificationService;
		this.clock = clock;
		this.userRateLimiter = userRateLimiter;
		this.behavioralTimingGuard = behavioralTimingGuard;
		this.ageGate = ageGate;
		this.sanctionGate = sanctionGate;
		this.reach = reach;
		this.corporateProfiles = corporateProfiles;
	}

	@Transactional
	public Conversation createConversation(String kind, String title, List<String> participantIds, String createdBy) {
		// JOB and SERVICE conversations are opened by their own flows (and exempt from the minor
		// rule); the generic endpoint only creates person-to-person conversations.
		String normalizedKind = kind == null || kind.isBlank() ? "DIRECT" : kind.trim().toUpperCase(java.util.Locale.ROOT);
		if (!"DIRECT".equals(normalizedKind) && !"GROUP".equals(normalizedKind)) {
			throw new ApiException(400, "INVALID_CONVERSATION_KIND", "Tipo de conversa invalido.");
		}
		ageGate.requireCanWrite(createdBy);
		if (participantIds == null || participantIds.isEmpty()) {
			throw new ApiException(400, "INVALID_PARTICIPANTS", "Informe pelo menos um participante.");
		}
		// O limite é aplicado à lista crua, antes de qualquer consulta: 101 ids não podem virar
		// 101 buscas. Depois disso, a política resolve o conjunto inteiro numa leitura em lote.
		long distinct = participantIds.stream()
			.filter(raw -> raw != null && !raw.isBlank())
			.map(String::trim)
			.distinct()
			.count();
		if (distinct == 0) {
			throw new ApiException(400, "INVALID_PARTICIPANTS", "Informe pelo menos um participante.");
		}
		if (distinct > 100) {
			throw new ApiException(400, "TOO_MANY_PARTICIPANTS",
				"Uma conversa pode ter no maximo 100 participantes.");
		}
		// Validação comum a TODO kind (formato, existência, banimento, bloqueio, idade) e devolve o
		// conjunto normalizado. Roda ANTES do primeiro save: antes, uma conversa era criada e só
		// depois o destinatário era checado, então um id inexistente deixava uma conversa órfã.
		List<String> unique = reach.resolveParticipants(normalizedKind, createdBy, participantIds);
		// A DM 1:1 is one thread per pair: opening it again from the inbox search returns the same
		// conversation instead of a duplicate (the /direct endpoint already worked this way).
		if ("DIRECT".equals(normalizedKind) && unique.size() == 2) {
			String otherId = unique.stream().filter(pid -> !pid.equals(createdBy)).findFirst().orElseThrow();
			var existing = repository.findPairByKind(createdBy, otherId, "DIRECT");
			if (existing.isPresent()) {
				return existing.get();
			}
		}
		String id = "conversation_" + UUID.randomUUID().toString().replace("-", "");
		Conversation conversation = Conversation.create(id, normalizedKind, title, createdBy, clock.instant());
		repository.saveConversation(conversation);
		for (String pid : unique) {
			repository.saveParticipant(ConversationParticipant.create(id, pid, clock.instant()));
		}
		return conversation;
	}

	/** DM social entre dois usuarios: devolve a existente ou cria (com os dois como participantes). */
	@Transactional
	public String directConversationBetween(String userA, String userB) {
		return directConversationBetween(userA, userB, "DIRECT");
	}

	/**
	 * Conversa 1:1 de um KIND (origem) entre duas pessoas: devolve a existente daquele kind ou cria.
	 * Cada kind e uma conversa propria: a candidatura (JOB) nunca cai na DM social (DIRECT) — e o
	 * que separa a caixa profissional da social sem duplicar a mesma conversa.
	 */
	@Transactional
	public String directConversationBetween(String userA, String userB, String kind) {
		return pairConversation(userA, userB, kind, null);
	}

	/**
	 * Conversa de SERVICO entre duas pessoas: a que o botao do card de servico abre.
	 *
	 * <p>Ela e separada da conversa direta porque tem ASSUNTO (o tipo do servico e o pedido da
	 * contratacao) e porque o prestador precisa de uma aba propria na caixa de entrada — a conversa
	 * direta nao diz do que se trata. Clicar duas vezes no botao nao abre duas conversas: a
	 * existente e reaproveitada.
	 */
	@Transactional
	public String serviceConversationBetween(String userA, String userB, String assunto) {
		return pairConversation(userA, userB, "SERVICE", assunto);
	}

	/**
	 * Conversa de PROPOSTA de freela entre quem propoe e quem publicou: profissional, uma por par
	 * (a segunda proposta para a mesma pessoa continua na mesma conversa).
	 */
	@Transactional
	public String freelanceConversationBetween(String proposerId, String posterId, String title) {
		return pairConversation(proposerId, posterId, "FREELANCE", title);
	}

	/**
	 * DM corporativa entre duas pessoas: o iniciador assina com a identidade profissional.
	 * Exige perfil profissional ativo do iniciador; o destinatario nao precisa ter.
	 */
	@Transactional
	public String businessDirectConversation(String initiatorId, String targetUserId) {
		corporateProfiles.requireActive(initiatorId);
		return pairConversation(initiatorId, targetUserId, "BUSINESS_DIRECT", null);
	}

	private String pairConversation(String userA, String userB, String kind, String title) {
		reach.requireMayOpenPair(kind, userA, userB);
		var existing = repository.findPairByKind(userA, userB, kind);
		if (existing.isPresent()) {
			return existing.get().id();
		}
		String id = "conversation_" + java.util.UUID.randomUUID().toString().replace("-", "");
		repository.saveConversation(Conversation.create(id, kind, title, userA, clock.instant()));
		repository.saveParticipant(ConversationParticipant.create(id, userA, clock.instant()));
		repository.saveParticipant(ConversationParticipant.create(id, userB, clock.instant()));
		return id;
	}

	@Transactional
	public Message sendMessage(String conversationId, String senderId, String text) {
		return sendMessage(conversationId, senderId, text, java.util.List.of());
	}

	@Transactional
	public Message sendMessage(String conversationId, String senderId, String text,
			java.util.List<String> mediaIds) {
		return sendMessage(conversationId, senderId, text, mediaIds, false);
	}

	@Transactional
	public Message sendMessage(String conversationId, String senderId, String text,
			java.util.List<String> mediaIds, boolean mediaSpoiler) {
		return sendMessage(conversationId, senderId, text, mediaIds, mediaSpoiler, null);
	}

	@Transactional
	public Message sendMessage(String conversationId, String senderId, String text,
			java.util.List<String> mediaIds, boolean mediaSpoiler, String replyToId) {
		return sendMessage(conversationId, senderId, text, mediaIds, mediaSpoiler, replyToId, null);
	}

	@Transactional
	public Message sendMessage(String conversationId, String senderId, String text,
			java.util.List<String> mediaIds, boolean mediaSpoiler, String replyToId, String topicId) {
		// ECA Digital: sem data de nascimento declarada, nao envia mensagem (tela de regularizacao).
		ageGate.requireCanWrite(senderId);
		// Sancao de moderacao: conta restrita nao manda mensagem. O canal privado e onde a
		// moderacao nao enxerga, entao deixar a conversa aberta era a forma mais facil de a
		// restricao ser contornada.
		sanctionGate.requireNotRestricted(senderId);
		userRateLimiter.require(senderId, UserRateLimiter.SEND_MESSAGE);
		behavioralTimingGuard.record(senderId);
		Conversation conversation = repository.findConversationById(conversationId)
			.orElseThrow(() -> new ApiException(404, "CONVERSATION_NOT_FOUND", "Conversa nao encontrada."));
		// Uma leitura de participantes serve a tudo: checagem de participante, alcance, fan-out de
		// notificacoes e aviso de mudanca. Antes a mesma lista era lida tres vezes por envio.
		List<ConversationParticipant> participants = repository.findParticipantsByConversation(conversationId);
		if (participants.stream().noneMatch(p -> p.userId().equals(senderId))) {
			throw new ApiException(403, "NOT_PARTICIPANT", "Voce nao participa desta conversa.");
		}
		requireBusinessDirectInitiatorProfile(conversation, senderId);
		requireMayReachParticipants(conversation, senderId, participants);
		java.util.List<String> midias = mediaIds == null ? java.util.List.of()
			: mediaIds.stream().filter(v -> v != null && !v.isBlank()).map(String::trim).distinct().toList();
		String corpo = text == null ? "" : text.trim();
		if (corpo.isEmpty() && midias.isEmpty()) {
			throw new ApiException(400, "EMPTY_MESSAGE", "Escreva uma mensagem ou anexe uma midia.");
		}
		if (midias.size() > 4) {
			throw new ApiException(400, "TOO_MANY_MEDIA", "Anexe no maximo 4 midias por mensagem.");
		}
		// Reply: a mensagem citada precisa existir e pertencer a esta conversa.
		if (replyToId != null) {
			repository.findMessageById(replyToId)
				.filter(m -> m.conversationId().equals(conversationId))
				.orElseThrow(() -> new ApiException(400, "INVALID_REPLY", "Mensagem citada nao encontrada nesta conversa."));
		}
		// The inbox orders by updatedAt (#25), and this is the first write of the send (see
		// MessagingRepository#touchConversation). It also queues a double click behind the first
		// send, so the duplicate check below sees the message it created.
		repository.touchConversation(conversationId, clock.instant());
		// Duplo clique/retry: a MESMA mensagem (texto + mídias + citada) do mesmo remetente em até
		// 2 minutos devolve a linha já criada em vez de duplicar e notificar de novo. O reply
		// participa da igualdade: responder citados diferentes com o mesmo texto são envios novos.
		var duplicate = repository.findRecentDuplicate(conversationId, senderId, corpo,
			clock.instant().minusSeconds(DUPLICATE_WINDOW_SECONDS), replyToId);
		if (duplicate.isPresent() && duplicate.get().mediaIds().equals(midias)
				&& duplicate.get().mediaSpoiler() == mediaSpoiler) {
			return duplicate.get();
		}
		marcarMidiasPrivadas(senderId, midias);
		String id = "message_" + UUID.randomUUID().toString().replace("-", "");
		Message message = Message.create(id, conversationId, senderId, corpo, midias, mediaSpoiler, replyToId,
			nextMessageInstant(conversationId));
		if (topicId != null) {
			message.inTopic(topicId);
		}
		repository.saveMessage(message);
		// Ao enviar, a conversa fica lida para QUEM ENVIOU (PR #15) — antes o contador continuava
		// aceso mesmo com a conversa aberta. O read usa o instante DA mensagem: nextMessageInstant
		// pode nascer à frente do relógio (desempate de mesmo segundo), e um lastReadAt menor deixava
		// a própria mensagem do remetente contando como não lida para ele.
		repository.markRead(conversationId, senderId, message.createdAt());
		notificationService.markReadByHref(senderId, conversationHref(conversationId));
		String preview = corpo.isEmpty()
			? (midias.isEmpty() ? "Nova mensagem" : "Enviou uma midia")
			: (corpo.length() > 80 ? corpo.substring(0, 77) + "..." : corpo);
		notifyRecipients(conversation, participants, senderId, preview);
		publishChange(conversationId, participants);
		coins.recordPresence(senderId);
		return message;
	}

	/** Envia mensagem E2E: o texto já é ciphertext, o server não lê. */
	@Transactional
	public Message sendE2eMessage(String conversationId, String senderId, String ciphertext,
			String iv, java.util.List<String> mediaIds, boolean mediaSpoiler) {
		return sendE2eMessage(conversationId, senderId, ciphertext, iv, null, mediaIds, mediaSpoiler, null);
	}

	@Transactional
	public Message sendE2eMessage(String conversationId, String senderId, String ciphertext,
			String iv, String encryptedKeys, java.util.List<String> mediaIds, boolean mediaSpoiler, String replyToId) {
		return sendE2eMessage(conversationId, senderId, ciphertext, iv, encryptedKeys, mediaIds, mediaSpoiler,
			replyToId, null);
	}

	@Transactional
	public Message sendE2eMessage(String conversationId, String senderId, String ciphertext,
			String iv, String encryptedKeys, java.util.List<String> mediaIds, boolean mediaSpoiler, String replyToId,
			String topicId) {
		ageGate.requireCanWrite(senderId);
		sanctionGate.requireNotRestricted(senderId);
		userRateLimiter.require(senderId, UserRateLimiter.SEND_MESSAGE);
		behavioralTimingGuard.record(senderId);
		Conversation conversation = repository.findConversationById(conversationId)
			.orElseThrow(() -> new ApiException(404, "CONVERSATION_NOT_FOUND", "Conversa nao encontrada."));
		// Uma leitura de participantes serve a tudo (mesma economia do caminho em claro).
		List<ConversationParticipant> participants = repository.findParticipantsByConversation(conversationId);
		if (participants.stream().noneMatch(p -> p.userId().equals(senderId))) {
			throw new ApiException(403, "NOT_PARTICIPANT", "Voce nao participa desta conversa.");
		}
		requireBusinessDirectInitiatorProfile(conversation, senderId);
		requireMayReachParticipants(conversation, senderId, participants);
		if (ciphertext == null || ciphertext.isBlank()) {
			throw new ApiException(400, "EMPTY_MESSAGE", "Mensagem cifrada vazia.");
		}
		if (ciphertext.length() > 8000) {
			throw new ApiException(400, "MESSAGE_TOO_LONG", "Mensagem excede o tamanho maximo.");
		}
		if (iv == null || iv.isBlank() || iv.length() > 44) {
			throw new ApiException(400, "MISSING_IV", "IV obrigatorio para mensagem E2E.");
		}
		if (replyToId != null) {
			repository.findMessageById(replyToId)
				.filter(m -> m.conversationId().equals(conversationId))
				.orElseThrow(() -> new ApiException(400, "INVALID_REPLY", "Mensagem citada nao encontrada nesta conversa."));
		}
		java.util.List<String> midias = mediaIds == null ? java.util.List.of()
			: mediaIds.stream().filter(v -> v != null && !v.isBlank()).map(String::trim).distinct().toList();
		if (encryptedKeys != null && encryptedKeys.length() > 16000) {
			throw new ApiException(400, "ENCRYPTED_KEYS_TOO_LONG", "Chaves cifradas excedem o tamanho maximo.");
		}
		// Mesma ordem do caminho em claro: o touch e a primeira escrita do envio e faz o dedupe
		// abaixo enxergar a mensagem que o primeiro clique criou.
		repository.touchConversation(conversationId, clock.instant());
		// Duplo clique/retry: retry de transporte repete a mesma cifra e devolve a linha anterior
		// em vez de duplicar e notificar de novo (o caminho em claro ja fazia; o E2E nao tinha).
		// O reply participa da igualdade: reusar o mesmo envelope para citar outra mensagem e um
		// envio novo, e o contexto do segundo não pode colapsar no primeiro.
		var duplicate = repository.findRecentDuplicate(conversationId, senderId, ciphertext,
			clock.instant().minusSeconds(DUPLICATE_WINDOW_SECONDS), replyToId);
		if (duplicate.isPresent() && duplicate.get().e2e() && duplicate.get().mediaIds().equals(midias)
				&& duplicate.get().mediaSpoiler() == mediaSpoiler) {
			return duplicate.get();
		}
		marcarMidiasPrivadas(senderId, midias);
		String id = "message_" + UUID.randomUUID().toString().replace("-", "");
		Message message = encryptedKeys != null
			? Message.createE2ePerMessage(id, conversationId, senderId, ciphertext, iv, encryptedKeys,
				midias, mediaSpoiler, replyToId, nextMessageInstant(conversationId))
			: Message.createE2e(id, conversationId, senderId, ciphertext, iv, midias, mediaSpoiler,
				replyToId, nextMessageInstant(conversationId));
		if (topicId != null) {
			message.inTopic(topicId);
		}
		repository.saveMessage(message);
		// Ao enviar, a conversa fica lida para QUEM ENVIOU (PR #15). Mesma regra do caminho em
		// claro: o read usa o instante da mensagem, que pode estar à frente do relógio.
		repository.markRead(conversationId, senderId, message.createdAt());
		notificationService.markReadByHref(senderId, conversationHref(conversationId));
		notifyRecipients(conversation, participants, senderId, "Mensagem cifrada");
		publishChange(conversationId, participants);
		coins.recordPresence(senderId);
		return message;
	}

	/** Tells every participant's open message streams to refetch this conversation, after commit. */
	private void publishChange(String conversationId, List<ConversationParticipant> participants) {
		events.publishEvent(new ConversationChanged(conversationId,
			participants.stream().map(ConversationParticipant::userId).toList()));
	}

	/**
	 * One notification per conversation, counted, and one push per message tagged with the
	 * conversation (the new push replaces the previous one on the device). Nobody is notified about
	 * the conversation they have open on screen: they are reading the message as it arrives.
	 */
	/**
	 * Anexo de conversa e conteudo PRIVADO: marca o asset para que a barreira do fallback publico
	 * (MediaFallbackPolicy / MediaWriteWithFallback) o recuse tecnicamente. Se o objeto ja tiver
	 * sido gravado no fallback publico (fluxo antigo: upload antes do envio, durante uma queda da
	 * B7), o asset e mantido como esta mas fica marcado — a limpeza do objeto publico e feita fora
	 * do caminho de envio (ver docs/MIDIA-FALLBACK-GITHUB.md, limitacoes conhecidas).
	 */
	private void marcarMidiasPrivadas(String senderId, java.util.List<String> midias) {
		if (midias == null || midias.isEmpty()) {
			return;
		}
		com.socialcoisa.rede.media.application.port.out.MediaAssetRepository repository = mediaAssets.getIfAvailable();
		if (repository == null) {
			return;
		}
		for (String mediaId : midias) {
			repository.findById(mediaId).ifPresent(asset -> {
				// So marca o que e do remetente; id desconhecido ou de outro nao e tocado (e o
				// contrato antigo de mensagem segue aceitando o id como veio).
				if (asset.belongsTo(new com.socialcoisa.rede.feed.domain.UserId(senderId)) && !asset.privateContent()) {
					asset.markPrivateContent();
					repository.save(asset);
				}
			});
		}
	}

	private void notifyRecipients(Conversation conversation, List<ConversationParticipant> participants,
			String senderId, String preview) {
		String conversationId = conversation.id();
		for (ConversationParticipant p : participants) {
			if (p.userId().equals(senderId) || viewers.isViewing(p.userId(), conversationId)) {
				continue;
			}
			notificationService.createCountedAndPushed(p.userId(), messageNotificationKind(conversation),
				conversationNoticeGroup(conversationId), senderId, "Nova mensagem", preview,
				count -> count + " novas mensagens", conversationHref(conversationId), "Responder");
		}
	}

	/** Group of the conversation's notification, and the tag of its pushes (the app closes them by it). */
	static String conversationNoticeGroup(String conversationId) {
		return "conversation:" + conversationId;
	}

	static String conversationHref(String conversationId) {
		return "/api/conversations/" + conversationId;
	}

	/** Marks that {@code userId} has the conversation open on screen (heartbeat from the app). */
	public void viewing(String conversationId, String userId) {
		if (!repository.isParticipant(conversationId, userId)) {
			throw new ApiException(403, "NOT_PARTICIPANT", "Voce nao participa desta conversa.");
		}
		viewers.viewing(userId, conversationId);
	}

	/** The app left the conversation (closed, switched, or the tab went to the background). */
	public void leftConversation(String conversationId, String userId) {
		viewers.left(userId, conversationId);
	}

	/**
	 * Mensagem de conversa profissional (candidatura, servico) avisa como NEW_WORK_MESSAGE: e o que
	 * deixa o aviso na caixa profissional em vez da social.
	 */
	static String messageNotificationKind(Conversation conversation) {
		return ConversationContext.of(conversation.kind()) == ConversationContext.PROFESSIONAL
			? "NEW_WORK_MESSAGE" : "NEW_MESSAGE";
	}

	/** Blocks and minor protection, with the participants as they are at send time. */
	private void requireMayReachParticipants(Conversation conversation, String senderId,
			List<ConversationParticipant> participants) {
		List<String> recipients = participants.stream()
			.map(ConversationParticipant::userId)
			.filter(userId -> !userId.equals(senderId))
			.toList();
		reach.requireMaySend(conversation.kind(), senderId, recipients);
	}

	/**
	 * BUSINESS_DIRECT: so quem iniciou a conversa precisa de perfil profissional ativo.
	 * O destinatario responde com identidade social se nao tiver perfil. Nao afeta
	 * JOB/FREELANCE/SERVICE — esses kinds mantem o comportamento anterior.
	 */
	private void requireBusinessDirectInitiatorProfile(Conversation conversation, String senderId) {
		if ("BUSINESS_DIRECT".equals(conversation.kind()) && conversation.createdBy().equals(senderId)) {
			corporateProfiles.requireActive(senderId);
		}
	}




	@Transactional
	public void markRead(String conversationId, String userId) {
		if (!repository.isParticipant(conversationId, userId)) {
			throw new ApiException(403, "NOT_PARTICIPANT", "Voce nao participa desta conversa.");
		}
		// A leitura é monotônica: o desempate de mesmo segundo pode ter nascido mensagens À FRENTE
		// do relógio, e gravar o relógio atual deixava o lastReadAt atrás delas — o badge não zerava
		// (cf. auditoria de mensagens). Avança até a última mensagem da conversa quando ela passou.
		java.time.Instant readAt = repository.findLastMessage(conversationId)
			.map(Message::createdAt)
			.map(last -> last.isAfter(clock.instant()) ? last : clock.instant())
			.orElseGet(clock::instant);
		repository.markRead(conversationId, userId, readAt);
		// Read conversation, read notices: its message notifications leave the unread count too.
		notificationService.markReadByHref(userId, conversationHref(conversationId));
		// Read receipts: the other side sees "visto" without waiting for the next refetch.
		publishChange(conversationId, repository.findParticipantsByConversation(conversationId));
	}

	public List<Conversation> listConversations(String userId, java.time.Instant before, ConversationContext context,
			int limit) {
		return repository.findConversationsByUserId(userId, before, context, pageLimit(limit));
	}

	public int hideConversations(String userId, java.util.List<String> ids) {
		return repository.hideConversations(userId, ids, clock.instant());
	}

	/** As conversas arquivadas (apagadas so para quem chama). */
	public List<Conversation> listArchivedConversations(String userId, java.time.Instant before,
			ConversationContext context, int limit) {
		return repository.findArchivedConversationsByUserId(userId, before, context, pageLimit(limit));
	}

	/** Teto das listagens de conversas e mensagens (o limit ia direto ao PageRequest). */
	private static int pageLimit(int limit) {
		return Math.clamp(limit, 1, 100);
	}

	/** Restaurar: a conversa volta para a caixa de entrada de quem chamou. */
	public int unhideConversations(String userId, java.util.List<String> ids) {
		return repository.unhideConversations(userId, ids);
	}

	public boolean isParticipant(String conversationId, String userId) {
		return repository.isParticipant(conversationId, userId);
	}

	/**
	 * A mensagem existe e e mesmo desta conversa.
	 *
	 * O caminho da reacao recebe o id da conversa e o id da mensagem separados: sem esta conferencia,
	 * o id da conversa era decorativo e dava para reagir (e ler reacoes) em mensagem de conversa alheia.
	 */
	public boolean messageBelongsTo(String messageId, String conversationId) {
		return repository.findMessageById(messageId)
			.map(message -> message.conversationId().equals(conversationId))
			.orElse(false);
	}

	public Conversation getConversation(String id) {
		return repository.findConversationById(id)
			.orElseThrow(() -> new ApiException(404, "CONVERSATION_NOT_FOUND", "Conversa nao encontrada."));
	}

	public List<ConversationParticipant> getParticipants(String conversationId) {
		return repository.findParticipantsByConversation(conversationId);
	}

	/**
	 * Participantes de VARIAS conversas, agrupados por conversa, em uma consulta: a lista de
	 * conversas do app monta todas as linhas da caixa de entrada e nao pode consultar por item.
	 */
	public java.util.Map<String, List<ConversationParticipant>> getParticipantsByConversation(
			java.util.Collection<String> conversationIds) {
		java.util.Map<String, List<ConversationParticipant>> porConversa = new java.util.HashMap<>();
		for (ConversationParticipant participante : repository.findParticipantsByConversations(conversationIds)) {
			porConversa.computeIfAbsent(participante.conversationId(), chave -> new java.util.ArrayList<>())
				.add(participante);
		}
		return porConversa;
	}

	/**
	 * Nao-lidas de varias conversas do leitor em uma consulta. Conversa sem registro de leitura
	 * (ou sem mensagem) repete o contrato do {@link #countUnread(String, String)}: total ou zero.
	 */
	public java.util.Map<String, Integer> countUnreadByConversation(java.util.Collection<String> conversationIds,
			String userId) {
		return repository.countUnreadByConversations(conversationIds, userId);
	}

	public int countUnread(String conversationId, String userId) {
		return repository.countUnread(conversationId, userId);
	}

	public int countTotalUnread(String userId, ConversationContext context) {
		return repository.countTotalUnread(userId, context);
	}

	public List<Message> getMessages(String conversationId, String viewerId, java.time.Instant before, int limit) {
		return getMessages(conversationId, viewerId, before, null, limit);
	}

	public List<Message> getMessages(String conversationId, String viewerId, java.time.Instant before,
			String beforeId, int limit) {
		limit = pageLimit(limit);
		if (!repository.findConversationById(conversationId).isPresent()) {
			throw new ApiException(404, "CONVERSATION_NOT_FOUND", "Conversa nao encontrada.");
		}
		// O leitor entra na consulta: a mensagem que ELE apagou nao volta (para o outro continua).
		return repository.findMessagesByConversation(conversationId, viewerId, before, beforeId, limit);
	}

	/** A pagina de mensagens restrita a um topico do grupo (o filtro mora na consulta). */
	public List<Message> getMessagesInTopic(String conversationId, String viewerId, String topicId,
			java.time.Instant before, String beforeId, int limit) {
		limit = pageLimit(limit);
		if (!repository.findConversationById(conversationId).isPresent()) {
			throw new ApiException(404, "CONVERSATION_NOT_FOUND", "Conversa nao encontrada.");
		}
		return repository.findMessagesByConversationAndTopic(conversationId, viewerId, topicId, before, beforeId, limit);
	}

	/** "Apagar para mim" por mensagem: some so para quem apagou. */
	@Transactional
	public int hideMessages(String conversationId, String userId, java.util.List<String> messageIds) {
		if (!repository.isParticipant(conversationId, userId)) {
			throw new ApiException(403, "NOT_PARTICIPANT", "Voce nao participa desta conversa.");
		}
		List<String> ids = messageIds == null ? List.of() : messageIds.stream()
			.filter(id -> id != null && !id.isBlank()).map(String::trim).distinct().toList();
		if (ids.isEmpty()) {
			throw new ApiException(400, "EMPTY_MESSAGE_LIST", "Selecione ao menos uma mensagem.");
		}
		if (repository.countMessagesInConversation(conversationId, ids) != ids.size()) {
			throw new ApiException(404, "MESSAGE_NOT_FOUND", "Mensagem nao encontrada nesta conversa.");
		}
		return repository.hideMessages(userId, ids, clock.instant());
	}

	/** {@code from} is the sender's account id: the inbox marks the viewer's own last message. */
	public record LastMessagePreview(String text, boolean e2e, String iv, String encryptedKeys,
			java.time.Instant time, String from) {
		public static final LastMessagePreview EMPTY = new LastMessagePreview(null, false, null, null, null, null);
	}

	/**
	 * A ultima mensagem de cada conversa do lote em uma consulta; conversa sem mensagem recebe
	 * {@link LastMessagePreview#EMPTY}, como {@link #getLastMessagePreview(String)} devolveria.
	 *
	 * <p>{@code viewerId} entra na consulta para a previa respeitar "apagar para mim": o texto que
	 * a pessoa escondeu nao pode reaparecer na caixa de entrada.</p>
	 */
	public java.util.Map<String, LastMessagePreview> getLastMessagePreviewByConversation(
			java.util.Collection<String> conversationIds, String viewerId) {
		java.util.Map<String, LastMessagePreview> previas = new java.util.HashMap<>();
		repository.findLastMessagesByConversations(conversationIds, viewerId).forEach((conversationId, mensagem) ->
			previas.put(conversationId, new LastMessagePreview(mensagem.text(), mensagem.e2e(), mensagem.iv(),
				mensagem.encryptedKeys(), mensagem.createdAt(), mensagem.senderId())));
		return previas;
	}

	/**
	 * A previa que {@code viewerId} ve: a mensagem que ele apagou para si nao serve. Usado no
	 * detalhe da conversa, para a tela nao mostrar o texto que a pessoa limitou.
	 */
	public LastMessagePreview getVisibleLastMessagePreview(String conversationId, String viewerId) {
		return repository.findLastVisibleMessage(conversationId, viewerId)
			.map(m -> new LastMessagePreview(m.text(), m.e2e(), m.iv(), m.encryptedKeys(), m.createdAt(), m.senderId()))
			.orElse(LastMessagePreview.EMPTY);
	}

	/**
	 * Instante da nova mensagem, nunca antes da última da conversa.
	 *
	 * `messages.created_at` guarda segundos: duas mensagens enviadas no mesmo segundo empatavam, e
	 * a consulta da última mensagem (a prévia do chat) devolvia uma delas por acaso — a prévia
	 * repetia o conteúdo antigo. Avançar 1s quando o segundo empata tira o empate da jogada.
	 */
	private java.time.Instant nextMessageInstant(String conversationId) {
		java.time.Instant now = clock.instant();
		return repository.findLastMessage(conversationId)
			.map(Message::createdAt)
			.map(last -> {
				var nowSecond = now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
				var lastSecond = last.truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
				return nowSecond.isAfter(lastSecond) ? now : lastSecond.plusSeconds(1);
			})
			.orElse(now);
	}

	@Transactional
	public boolean addReaction(String messageId, String userId, ReactionType type) {
		String id = "mreac_" + UUID.randomUUID().toString().replace("-", "");
		boolean added = repository.addMessageReaction(id, messageId, userId, type, clock.instant());
		if (added) {
			coins.recordPresence(userId);
			repository.findMessageById(messageId).ifPresent(message -> publishChange(message.conversationId(),
				repository.findParticipantsByConversation(message.conversationId())));
		}
		return added;
	}

	public List<MessagingRepository.ReactionSummary> getReactions(String messageId) {
		return repository.findReactionsByMessageId(messageId);
	}


	/**
	 * Resumo das reações de VÁRIAS mensagens (contagem por tipo + a reação de quem está vendo),
	 * em uma consulta só — o histórico não faz N+1 para desenhar os emojis.
	 */
	public java.util.Map<String, MessageReactionSummary> reactionSummaries(
			java.util.Collection<String> messageIds, String viewerId) {
		java.util.Map<String, java.util.Map<String, Integer>> counts = new java.util.LinkedHashMap<>();
		java.util.Map<String, String> mine = new java.util.HashMap<>();
		for (var row : repository.findReactionsByMessageIds(messageIds)) {
			counts.computeIfAbsent(row.messageId(), key -> new java.util.LinkedHashMap<>())
				.merge(row.type().name(), 1, Integer::sum);
			if (viewerId != null && viewerId.equals(row.userId())) {
				mine.put(row.messageId(), row.type().name());
			}
		}
		java.util.Map<String, MessageReactionSummary> out = new java.util.HashMap<>();
		counts.forEach((messageId, byType) -> out.put(messageId,
			new MessageReactionSummary(byType, mine.get(messageId))));
		return out;
	}

	public record MessageReactionSummary(java.util.Map<String, Integer> counts, String myReaction) {
	}

}
