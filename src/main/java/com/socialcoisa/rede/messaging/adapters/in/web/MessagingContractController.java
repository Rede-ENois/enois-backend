package com.socialcoisa.rede.messaging.adapters.in.web;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.feed.domain.ReactionType;
import com.socialcoisa.rede.idempotency.application.CommandResponse;
import com.socialcoisa.rede.idempotency.application.IdempotencyApplicationService;
import com.socialcoisa.rede.messaging.adapters.in.web.ConsultaConversasHttp.ConversationDetailView;
import com.socialcoisa.rede.messaging.adapters.in.web.ConsultaConversasHttp.ConversationView;
import com.socialcoisa.rede.messaging.adapters.in.web.ConsultaConversasHttp.MessageView;
import com.socialcoisa.rede.messaging.application.ConversationReachPolicy;
import com.socialcoisa.rede.messaging.application.MessagingService;
import com.socialcoisa.rede.messaging.application.port.out.MessagingRepository;
import com.socialcoisa.rede.messaging.domain.Conversation;
import com.socialcoisa.rede.messaging.domain.ConversationParticipant;
import com.socialcoisa.rede.messaging.domain.Message;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.shared.web.PageResponse;
import com.socialcoisa.rede.shared.web.StatusResponse;

@RestController
@RequestMapping("/conversations")
class MessagingContractController {

	private final IdempotencyApplicationService idempotency;
	private final CurrentUserResolver currentUserResolver;
	private final MessagingService messagingService;
	private final ConversationReachPolicy reachPolicy;
	private final ConsultaConversasHttp consultas;

	MessagingContractController(IdempotencyApplicationService idempotency, CurrentUserResolver currentUserResolver,
			MessagingService messagingService, ConversationReachPolicy reachPolicy, ConsultaConversasHttp consultas) {
		this.idempotency = idempotency;
		this.currentUserResolver = currentUserResolver;
		this.messagingService = messagingService;
		this.reachPolicy = reachPolicy;
		this.consultas = consultas;
	}

	@GetMapping
	PageResponse<ConversationView> conversations(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit,
			@RequestParam(required = false) String context) {
		return consultas.conversations(sessionToken, cursor, limit, context);
	}

	@GetMapping("/unread-count")
	Map<String, Integer> unreadCount(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(required = false) String context) {
		return consultas.unreadCount(sessionToken, context);
	}

	@GetMapping("/search")
	PageResponse<ConversationView> search(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(required = false) String q, @RequestParam(defaultValue = "20") int limit,
			@RequestParam(required = false) String context) {
		return consultas.search(sessionToken, q, limit, context);
	}

	@GetMapping("/{conversationId}")
	ConversationDetailView conversation(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String conversationId) {
		return consultas.conversation(sessionToken, conversationId);
	}

	@GetMapping("/{conversationId}/messages")
	PageResponse<MessageView> messages(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String conversationId, @RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "50") int limit) {
		return consultas.messages(sessionToken, conversationId, cursor, limit);
	}

	/**
	 * "Apagar para mim" por MENSAGEM: some so para quem apagou (o outro participante mantem).
	 *
	 * Diferente do apagar a conversa inteira (`/conversations/hide`), aqui a pessoa escolhe o que
	 * sumiu — mesmo padrao do inbox: selecionar, selecionar tudo, apagar.
	 */
	@PostMapping("/{conversationId}/messages/hide")
	ResponseEntity<String> hideMessages(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String conversationId, @RequestBody HideConversationsRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		if (!messagingService.isParticipant(conversationId, user.id().value())) {
			throw new ApiException(403, "NOT_PARTICIPANT", "Voce nao participa desta conversa.");
		}
		List<String> ids = request.ids() == null ? List.of()
			: request.ids().stream().filter(id -> id != null && !id.isBlank()).map(String::trim).distinct().toList();
		if (ids.isEmpty()) {
			throw new ApiException(400, "EMPTY_MESSAGE_LIST", "Selecione ao menos uma mensagem.");
		}
		String hash = idempotency.hash(Map.of("conversationId", conversationId, "ids", ids));
		return idempotency.execute(user.id(), "POST", "/api/conversations/{conversationId}/messages/hide",
			idempotencyKey, hash, () -> {
				int hidden = messagingService.hideMessages(conversationId, user.id().value(), ids);
				return new CommandResponse(200, Map.of("hidden", hidden));
			});
	}

	@PostMapping("/{conversationId}/messages")
	ResponseEntity<String> send(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String conversationId, @RequestBody SendMessageRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		// O hash cobre o payload INTEIRO do envio. Faltando e2e/iv/encryptedKeys/replyToId, dois
		// envios diferentes com a mesma chave viravam replay do primeiro: o segundo conteudo (e a
		// cifra dele) nunca chegava a ser gravado.
		java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
		payload.put("conversationId", conversationId);
		payload.put("text", request.text() == null ? "" : request.text());
		payload.put("mediaIds", request.mediaIds() == null ? List.of() : request.mediaIds());
		payload.put("mediaSpoiler", Boolean.TRUE.equals(request.mediaSpoiler()));
		payload.put("e2e", Boolean.TRUE.equals(request.e2e()));
		payload.put("iv", request.iv() == null ? "" : request.iv());
		payload.put("encryptedKeys", request.encryptedKeys() == null ? "" : request.encryptedKeys());
		payload.put("replyToId", request.replyToId() == null ? "" : request.replyToId());
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "POST", "/api/conversations/{conversationId}/messages", idempotencyKey,
			hash, () -> {
				Message msg;
				String replyTo = request.replyToId() != null && !request.replyToId().isBlank()
					? request.replyToId().trim() : null;
				if (Boolean.TRUE.equals(request.e2e())) {
					msg = messagingService.sendE2eMessage(conversationId, user.id().value(), request.text(),
						request.iv(), request.encryptedKeys(), request.mediaIds(),
						Boolean.TRUE.equals(request.mediaSpoiler()), replyTo);
				}
				else {
					msg = messagingService.sendMessage(conversationId, user.id().value(), request.text(),
						request.mediaIds(), Boolean.TRUE.equals(request.mediaSpoiler()), replyTo);
				}
				return new CommandResponse(201, new MessageView(msg.id(), msg.conversationId(), msg.senderId(),
					msg.text(), msg.mediaIds(),
					msg.createdAt() != null ? msg.createdAt().toString() : null, java.util.Map.of(), null,
					msg.mediaSpoiler(), msg.e2e(), msg.iv(), msg.encryptedKeys(), msg.replyToId(), null));
			});
	}

	@PostMapping("/{conversationId}/read")
	ResponseEntity<String> read(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String conversationId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(Map.of("conversationId", conversationId));
		return idempotency.execute(user.id(), "POST", "/api/conversations/{conversationId}/read", idempotencyKey, hash,
			() -> {
				messagingService.markRead(conversationId, user.id().value());
				return new CommandResponse(200, new StatusResponse(conversationId, "READ"));
			});
	}

	/**
	 * Heartbeat da conversa aberta na tela: enquanto chega (a cada ~20s), mensagens novas desta
	 * conversa nao viram notificacao nem push para quem esta olhando. Sem idempotencia: repetir e
	 * o proprio uso.
	 */
	@PostMapping("/{conversationId}/viewing")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void viewing(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String conversationId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		messagingService.viewing(conversationId, user.id().value());
	}

	/** A conversa saiu da tela (fechou, trocou, ou a aba foi para o fundo): volta a notificar. */
	@DeleteMapping("/{conversationId}/viewing")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void leftConversation(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String conversationId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		messagingService.leftConversation(conversationId, user.id().value());
	}

	/**
	 * Abre (ou reaproveita) a conversa direta com um usuario — e o que o botao "Mensagem" do perfil
	 * chama. Nao cria conversa duplicada: devolve a existente quando ja ha uma entre os dois.
	 */
	@PostMapping("/direct")
	ResponseEntity<String> direct(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@RequestBody DirectConversationRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String otherId = resolveRecipient("DIRECT", user, request.userId());
		Map<String, Object> payload = Map.of("direct", otherId);
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "POST", "/api/conversations/direct", idempotencyKey, hash, () -> {
			String conversationId = messagingService.directConversationBetween(user.id().value(), otherId);
			var participants = messagingService.getParticipants(conversationId);
			List<String> pIds = participants.stream()
				.map(ConversationParticipant::userId)
				.toList();
			return new CommandResponse(200, consultas.toDetailView(conversationId, "DIRECT", null, pIds,
				messagingService.countUnread(conversationId, user.id().value()),
				ConsultaConversasHttp.otherLastReadAt(participants, user.id().value()), user.id().value()));
		});
	}

	/**
	 * Abre (ou reaproveita) a DM corporativa com um usuario — o botao "Mensagem" do perfil
	 * profissional. Exige perfil profissional ativo do iniciador; o destinatario nao precisa ter.
	 */
	@PostMapping("/business-direct")
	ResponseEntity<String> businessDirect(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@RequestBody DirectConversationRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String otherId = resolveRecipient("BUSINESS_DIRECT", user, request.userId());
		Map<String, Object> payload = Map.of("business-direct", otherId);
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "POST", "/api/conversations/business-direct", idempotencyKey, hash, () -> {
			String conversationId = messagingService.businessDirectConversation(user.id().value(), otherId);
			var participants = messagingService.getParticipants(conversationId);
			List<String> pIds = participants.stream()
				.map(ConversationParticipant::userId)
				.toList();
			return new CommandResponse(200, consultas.toDetailView(conversationId, "BUSINESS_DIRECT", null, pIds,
				messagingService.countUnread(conversationId, user.id().value()),
				ConsultaConversasHttp.otherLastReadAt(participants, user.id().value()), user.id().value()));
		});
	}

	/**
	 * "Apagar para mim" em massa: esconde as conversas escolhidas SO para quem chama. O outro
	 * participante mantem a conversa. Aceita a lista de ids.
	 */
	@PostMapping("/hide")
	ResponseEntity<String> hide(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@RequestBody HideConversationsRequest request) {
		return consultas.alterarArquivo(sessionToken, idempotencyKey, request.ids(), false);
	}

	/** As conversas que a pessoa apagou para si — a tela de arquivadas. */
	@GetMapping("/archived")
	PageResponse<ConversationView> archived(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit,
			@RequestParam(required = false) String context) {
		return consultas.archived(sessionToken, cursor, limit, context);
	}

	/** Restaurar: desfaz o "apagar para mim" das conversas escolhidas. */
	@PostMapping("/unhide")
	ResponseEntity<String> unhide(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@RequestBody HideConversationsRequest request) {
		return consultas.alterarArquivo(sessionToken, idempotencyKey, request.ids(), true);
	}

	@PostMapping
	ResponseEntity<String> create(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@RequestBody CreateConversationRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(request);
		return idempotency.execute(user.id(), "POST", "/api/conversations", idempotencyKey, hash,
			() -> {
				Conversation c = messagingService.createConversation(request.kind(), request.title(),
					request.participantIds(), user.id().value());
				var participants = messagingService.getParticipants(c.id());
				List<String> pIds = participants.stream()
					.map(ConversationParticipant::userId)
					.toList();
				return new CommandResponse(201, consultas.toDetailView(c.id(), c.kind(), c.title(), pIds,
					messagingService.countUnread(c.id(), user.id().value()),
					ConsultaConversasHttp.otherLastReadAt(participants, user.id().value()), user.id().value()));
			});
	}

	@PostMapping("/{conversationId}/messages/{messageId}/reactions")
	ResponseEntity<String> reactToMessage(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String conversationId, @PathVariable String messageId,
			@RequestBody ReactToMessageRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireMessageInConversation(conversationId, messageId, user.id().value());
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("messageId", messageId);
		payload.put("type", request.type() == null ? "" : request.type());
		String hash = idempotency.hash(payload);
		return idempotency.execute(user.id(), "POST", "/api/conversations/{conversationId}/messages/{messageId}/reactions",
			idempotencyKey, hash, () -> {
				boolean added = messagingService.addReaction(messageId, user.id().value(), request.type());
				return new CommandResponse(200, Map.of("status", added ? "REACTED" : "REMOVED"));
			});
	}

	@GetMapping("/{conversationId}/messages/{messageId}/reactions")
	Object listMessageReactions(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String conversationId, @PathVariable String messageId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		requireMessageInConversation(conversationId, messageId, user.id().value());
		var reactions = messagingService.getReactions(messageId);
		var summary = reactions.stream()
			.collect(Collectors.groupingBy(MessagingRepository.ReactionSummary::type, Collectors.counting()));
		return Map.of("messageId", messageId, "summary", summary, "reactions", reactions);
	}

	/** Participa da conversa E a mensagem e dela: e o que o id da conversa no caminho promete. */
	private void requireMessageInConversation(String conversationId, String messageId, String userId) {
		if (!messagingService.isParticipant(conversationId, userId)) {
			throw new ApiException(403, "NOT_PARTICIPANT", "Voce nao participa desta conversa.");
		}
		if (!messagingService.messageBelongsTo(messageId, conversationId)) {
			throw new ApiException(404, "MESSAGE_NOT_FOUND", "Mensagem nao encontrada nesta conversa.");
		}
	}

	record ReactToMessageRequest(ReactionType type) {
	}

	/**
	 * Resolve o destinatário pela política única de alcance. Antes esta rota só olhava bloqueio:
	 * um id inexistente, excluído ou banido virava participante de uma conversa criada.
	 */
	private String resolveRecipient(String kind, CurrentUser user, String rawUserId) {
		return reachPolicy.resolveRecipient(kind, user.id().value(), rawUserId);
	}

	record CreateConversationRequest(String kind, String title, List<String> participantIds) {
	}

	record DirectConversationRequest(String userId) {
	}

	record HideConversationsRequest(List<String> ids) {
	}

	record SendMessageRequest(String text, List<String> mediaIds, Boolean mediaSpoiler,
			Boolean e2e, String iv, String encryptedKeys, String replyToId) {
	}

}
