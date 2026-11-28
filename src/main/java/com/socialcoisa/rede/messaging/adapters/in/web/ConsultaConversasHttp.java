package com.socialcoisa.rede.messaging.adapters.in.web;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.http.ResponseEntity;

import com.socialcoisa.rede.corporate.application.CorporateProfileService;
import com.socialcoisa.rede.corporate.domain.CorporateProfile;
import com.socialcoisa.rede.idempotency.application.CommandResponse;
import com.socialcoisa.rede.idempotency.application.IdempotencyApplicationService;
import com.socialcoisa.rede.messaging.application.MessageReplyReader;
import com.socialcoisa.rede.messaging.application.MessagingService;
import com.socialcoisa.rede.messaging.domain.Conversation;
import com.socialcoisa.rede.messaging.domain.ConversationContext;
import com.socialcoisa.rede.messaging.domain.ConversationParticipant;
import com.socialcoisa.rede.messaging.domain.Message;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.shared.web.CursorCodec;
import com.socialcoisa.rede.shared.web.PageResponse;

@Component
public class ConsultaConversasHttp {

	private final CurrentUserResolver currentUserResolver;
	private final MessagingService messagingService;
	private final MessageReplyReader messageReplyReader;
	private final CursorCodec cursorCodec;
	private final CorporateProfileService corporateProfiles;
	private final IdempotencyApplicationService idempotency;

	ConsultaConversasHttp(CurrentUserResolver currentUserResolver, MessagingService messagingService,
			MessageReplyReader messageReplyReader, CursorCodec cursorCodec, CorporateProfileService corporateProfiles,
			IdempotencyApplicationService idempotency) {
		this.currentUserResolver = currentUserResolver;
		this.messagingService = messagingService;
		this.messageReplyReader = messageReplyReader;
		this.cursorCodec = cursorCodec;
		this.corporateProfiles = corporateProfiles;
		this.idempotency = idempotency;
	}

	public ResponseEntity<String> alterarArquivo(String token, String chave, List<String> ids, boolean restaurar) {
		CurrentUser usuario = currentUserResolver.resolve(token);
		List<String> conversas = ids == null ? List.of() : ids.stream().filter(id -> id != null && !id.isBlank())
			.map(String::trim).distinct().toList();
		if (conversas.isEmpty()) {
			throw new ApiException(400, "EMPTY_CONVERSATION_LIST", "Selecione ao menos uma conversa.");
		}
		String hash = idempotency.hash(Map.of("ids", conversas));
		String rota = restaurar ? "/api/conversations/unhide" : "/api/conversations/hide";
		return idempotency.execute(usuario.id(), "POST", rota, chave, hash, () -> {
			int total = restaurar ? messagingService.unhideConversations(usuario.id().value(), conversas)
				: messagingService.hideConversations(usuario.id().value(), conversas);
			return new CommandResponse(200, Map.of(restaurar ? "restored" : "hidden", total));
		});
	}

	/**
	 * Monta as linhas da caixa de entrada em consultas EM LOTE (participantes, nao-lidas e ultima
	 * mensagem de todas as conversas de uma vez). Antes cada conversa pagava 4 consultas: uma
	 * pagina de 20 conversas virava ~80 idas ao banco na rota que o app mais abre.
	 */
	private List<ConversationView> inbox(List<Conversation> conversations, String userId) {
		List<String> conversationIds = conversations.stream().map(Conversation::id).toList();
		var participantsByConversation = messagingService.getParticipantsByConversation(conversationIds);
		var unreadByConversation = messagingService.countUnreadByConversation(conversationIds, userId);
		var lastMessages = messagingService.getLastMessagePreviewByConversation(conversationIds, userId);
		// Identidades profissionais da pagina inteira em UMA consulta: antes cada conversa
		// profissional chamava activeByUserIds na propria linha, repetindo o mesmo SELECT por item.
		var professionalIds = conversations.stream()
			.filter(c -> ConversationContext.of(c.kind()) == ConversationContext.PROFESSIONAL)
			.flatMap(c -> participantsByConversation.getOrDefault(c.id(), List.of()).stream())
			.map(ConversationParticipant::userId)
			.distinct()
			.toList();
		var identities = identitiesOf(professionalIds);
		return conversations.stream()
			.map(c -> {
				var participants = participantsByConversation.getOrDefault(c.id(), List.of());
				List<String> pIds = participants.stream()
					.map(ConversationParticipant::userId)
					.toList();
				return toView(c.id(), userId, c.kind(), c.title(), pIds,
					unreadByConversation.getOrDefault(c.id(), 0),
					otherLastReadAt(participants, userId),
					lastMessages.getOrDefault(c.id(), MessagingService.LastMessagePreview.EMPTY),
					identities);
			})
			.toList();
	}

	public PageResponse<ConversationView> conversations(String sessionToken,
			String cursor, int limit,
			String context) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		limit = Math.clamp(limit, 1, 100);
		Instant before = cursorCodec.decode(cursor).orElse(null);
		List<Conversation> conversations = messagingService.listConversations(user.id().value(), before,
			parseContext(context), limit);
		List<ConversationView> items = inbox(conversations, user.id().value());
		String nextCursor = conversations.size() == limit
			? cursorCodec.encode(conversations.get(conversations.size() - 1).updatedAt()) : null;
		return new PageResponse<>(items, nextCursor);
	}

	public Map<String, Integer> unreadCount(String sessionToken,
			String context) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return Map.of("count", messagingService.countTotalUnread(user.id().value(), parseContext(context)));
	}

	public PageResponse<ConversationView> search(String sessionToken,
			String q, int limit,
			String context) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		limit = Math.clamp(limit, 1, 100);
		List<Conversation> conversations = messagingService.listConversations(user.id().value(), null,
			parseContext(context), limit);
		String query = q != null ? q.toLowerCase() : "";
		List<ConversationView> items = inbox(
			conversations.stream()
				.filter(c -> query.isEmpty() || (c.title() != null && c.title().toLowerCase().contains(query)))
				.toList(),
			user.id().value());
		return new PageResponse<>(items, null);
	}

	public ConversationDetailView conversation(String sessionToken,
			String conversationId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		if (!messagingService.isParticipant(conversationId, user.id().value())) {
			throw new ApiException(403, "NOT_PARTICIPANT", "Voce nao participa desta conversa.");
		}
		Conversation c = messagingService.getConversation(conversationId);
		var participants = messagingService.getParticipants(c.id());
		List<String> pIds = participants.stream()
			.map(ConversationParticipant::userId)
			.toList();
		return toDetailView(c.id(), c.kind(), c.title(), pIds,
			messagingService.countUnread(c.id(), user.id().value()),
			otherLastReadAt(participants, user.id().value()), user.id().value());
	}

	public PageResponse<MessageView> messages(String sessionToken,
			String conversationId, String cursor,
			int limit) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		if (!messagingService.isParticipant(conversationId, user.id().value())) {
			throw new ApiException(403, "NOT_PARTICIPANT", "Voce nao participa desta conversa.");
		}
		limit = Math.clamp(limit, 1, 100);
		var pageCursor = cursorCodec.decodePage(cursor);
		Instant before = pageCursor.map(CursorCodec.PageCursor::instant).orElse(null);
		String beforeId = pageCursor.map(CursorCodec.PageCursor::tieBreak).orElse(null);
		List<Message> msgs = messagingService.getMessages(conversationId, user.id().value(), before, beforeId, limit);
		var summaries = messagingService.reactionSummaries(msgs.stream().map(Message::id).toList(),
			user.id().value());
		// Carrega em batch as mensagens citadas (reply) da página, sem N+1.
		java.util.Set<String> replyIds = msgs.stream()
			.map(Message::replyToId).filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
		java.util.Map<String, Message> repliedMessages = messageReplyReader
			.findVisible(conversationId, user.id().value(), replyIds).stream()
			.collect(java.util.stream.Collectors.toMap(Message::id, java.util.function.Function.identity()));
		var items = msgs.stream()
			.map(m -> {
				var summary = summaries.get(m.id());
				ReplyView replyView = null;
				if (m.replyToId() != null) {
					Message replied = repliedMessages.get(m.replyToId());
					if (replied != null) {
						// Ciphertext precisa chegar inteiro para o cliente conseguir decifrar.
						String replyText = !replied.e2e() && replied.text().length() > 100
							? replied.text().substring(0, 97) + "..." : replied.text();
						replyView = new ReplyView(replied.id(), replied.senderId(), replyText, replied.e2e(),
							replied.iv(), replied.encryptedKeys(), replied.mediaIds(), replied.mediaSpoiler());
					}
				}
				return new MessageView(m.id(), m.conversationId(), m.senderId(), m.text(), m.mediaIds(),
					m.createdAt() != null ? m.createdAt().toString() : null,
					summary == null ? java.util.Map.of() : summary.counts(),
					summary == null ? null : summary.myReaction(), m.mediaSpoiler(),
					m.e2e(), m.iv(), m.encryptedKeys(), m.replyToId(), replyView);
			})
			.toList();
		// Pagina cheia => ainda ha mensagens mais antigas: o cursor aponta para a mais antiga desta pagina,
		// com o id como desempate (duas mensagens podem compartilhar o segundo).
		String nextCursor = msgs.size() == limit && !msgs.isEmpty()
			? cursorCodec.encodePage(msgs.get(msgs.size() - 1).createdAt(), msgs.get(msgs.size() - 1).id()) : null;
		return new PageResponse<>(items, nextCursor);
	}

	/** As conversas que a pessoa apagou para si — a tela de arquivadas. */
	public PageResponse<ConversationView> archived(String sessionToken,
			String cursor, int limit,
			String context) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		limit = Math.clamp(limit, 1, 50);
		Instant before = cursorCodec.decode(cursor).orElse(null);
		List<Conversation> conversations = messagingService.listArchivedConversations(user.id().value(), before,
			parseContext(context), limit);
		List<ConversationView> items = inbox(conversations, user.id().value());
		String nextCursor = conversations.size() == limit
			? cursorCodec.encode(conversations.get(conversations.size() - 1).updatedAt()) : null;
		return new PageResponse<>(items, nextCursor);
	}

	/** Quem leu por último entre os OUTROS participantes (null = nunca abriu). */
	static String otherLastReadAt(List<ConversationParticipant> participants, String viewerId) {
		return participants.stream()
			.filter(participant -> !participant.userId().equals(viewerId))
			.map(ConversationParticipant::lastReadAt)
			.filter(java.util.Objects::nonNull)
			.max(java.time.Instant::compareTo)
			.map(java.time.Instant::toString)
			.orElse(null);
	}

	private ConversationView toView(String convId, String userId, String kind, String title,
			List<String> participantIds, int unread, String otherLastReadAt,
			MessagingService.LastMessagePreview preview, Map<String, IdentityView> identities) {
		ConversationContext context = ConversationContext.of(kind);
		return new ConversationView(convId, userId, kind, context.name(), title, participantIds,
			identitiesFor(context, participantIds, identities), preview.text(),
			preview.time() != null ? preview.time().toString() : null, unread,
			otherLastReadAt, preview.e2e(), preview.iv(), preview.encryptedKeys(), preview.from());
	}

	ConversationDetailView toDetailView(String convId, String kind, String title,
			List<String> participantIds, int unread, String otherLastReadAt, String viewerId) {
		var lm = messagingService.getVisibleLastMessagePreview(convId, viewerId);
		ConversationContext context = ConversationContext.of(kind);
		return new ConversationDetailView(convId, kind, context.name(), title, participantIds,
			identitiesOf(context, participantIds), lm.text(), unread, otherLastReadAt, lm.e2e(), lm.iv(),
			lm.encryptedKeys(), lm.from());
	}

	/**
	 * Who each participant IS in this conversation. A professional thread (application, hiring)
	 * shows the active professional identity (name, professional @, avatar), never the social one;
	 * a participant without an active professional profile is left out and the client falls back
	 * to the account profile. Social threads carry no entries.
	 */
	private Map<String, IdentityView> identitiesOf(ConversationContext context, List<String> participantIds) {
		if (context != ConversationContext.PROFESSIONAL) {
			return Map.of();
		}
		return identitiesOf(participantIds);
	}

	/** Lote da página inteira: uma ida ao banco para todas as conversas profissionais. */
	private Map<String, IdentityView> identitiesOf(List<String> userIds) {
		return corporateProfiles.activeByUserIds(userIds).values().stream()
			.collect(Collectors.toMap(CorporateProfile::userId, IdentityView::from));
	}

	/** Filtra do lote da página as identidades da conversa; conversa social não carrega nenhuma. */
	private Map<String, IdentityView> identitiesFor(ConversationContext context,
			List<String> participantIds, Map<String, IdentityView> pageIdentities) {
		if (context != ConversationContext.PROFESSIONAL) {
			return Map.of();
		}
		return participantIds.stream()
			.filter(pageIdentities::containsKey)
			.collect(Collectors.toMap(id -> id, pageIdentities::get));
	}

	/** Blank keeps every context (older clients); anything else must be SOCIAL or PROFESSIONAL. */
	private static ConversationContext parseContext(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return ConversationContext.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
		}
		catch (IllegalArgumentException unknown) {
			throw new ApiException(400, "INVALID_CONTEXT", "Contexto invalido: use SOCIAL ou PROFESSIONAL.");
		}
	}

	public record IdentityView(String identity, String username, String name, String avatar) {

		static IdentityView from(CorporateProfile profile) {
			return new IdentityView("CORPORATE", profile.username(), profile.name(),
				profile.avatar() == null ? "" : profile.avatar());
		}
	}

	public record ConversationView(String id, String userId, String kind, String context, String title,
			List<String> participantIds, Map<String, IdentityView> identities, String lastMessage, String time,
			int unread, String otherLastReadAt, boolean lastMessageE2e, String lastMessageIv,
			String lastMessageEncryptedKeys, String lastMessageFrom) {
	}

	public record ConversationDetailView(String id, String kind, String context, String title, List<String> participantIds,
			Map<String, IdentityView> identities, String lastMessage, int unread, String otherLastReadAt,
			boolean lastMessageE2e, String lastMessageIv, String lastMessageEncryptedKeys, String lastMessageFrom) {
	}

	public record MessageView(String id, String conversationId, String from, String text, List<String> mediaIds,
			String time, java.util.Map<String, Integer> reactions, String myReaction, boolean mediaSpoiler,
			boolean e2e, String iv, String encryptedKeys, String replyToId, ReplyView replyTo) {
	}

	public record ReplyView(String id, String from, String text, boolean e2e, String iv, String encryptedKeys,
			List<String> mediaIds, boolean mediaSpoiler) {
	}

}
