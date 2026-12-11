package com.socialcoisa.rede.notifications.domain;

import java.util.Map;

/**
 * The push category of each notification kind: the single place that decides which preference
 * toggle a kind obeys. A new kind must be added here (NotificationCategoryTests fails otherwise);
 * an unmapped kind falls back to SYSTEM, so it still respects one of the person's toggles.
 */
public enum NotificationCategory {

	/** Reactions, comments, replies, mentions and connections. */
	SOCIAL,
	MESSAGES,
	/** Groups, blogs, games and the group call ("Tamo junto"). */
	GROUPS,
	JOBS,
	PROJECTS,
	/** Support, microprojects and platform notices. */
	SYSTEM,
	/** Security, moderation and sanctions: always pushed, never configurable. */
	ALWAYS;

	private static final Map<String, NotificationCategory> BY_KIND = Map.ofEntries(
		Map.entry("SEGURANCA", ALWAYS),
		Map.entry("MODERACAO", ALWAYS),
		Map.entry("SANCAO", ALWAYS),
		Map.entry("RECURSO", ALWAYS),
		Map.entry("CONNECTION_REQUEST", SOCIAL),
		Map.entry("CONNECTION_ACCEPTED", SOCIAL),
		Map.entry("NEW_COMMENT", SOCIAL),
		Map.entry("NEW_REPLY", SOCIAL),
		Map.entry("NEW_REACTION", SOCIAL),
		Map.entry("POST_REPOSTED", SOCIAL),
		Map.entry("COMMENT_REACTION", SOCIAL),
		Map.entry("MENTION", SOCIAL),
		Map.entry("NEW_MESSAGE", MESSAGES),
		Map.entry("NEW_WORK_MESSAGE", MESSAGES),
		// Grupo de conversa (issue #915): entrada e saída no grupo de chat. MESSAGES porque o
		// assunto é a conversa — o grupo de conteúdo tem kinds próprios (GROUP_MEMBER_JOINED e
		// GROUP_MEMBER_REMOVED).
		Map.entry("CHAT_GROUP_MEMBER_ADDED", MESSAGES),
		Map.entry("CHAT_GROUP_MEMBER_REMOVED", MESSAGES),
		Map.entry("CALL_INCOMING", MESSAGES),
		Map.entry("CALL_MISSED", MESSAGES),
		Map.entry("CALL_ENDED", MESSAGES),
		Map.entry("CALL_GROUP_LIVE", GROUPS),
		Map.entry("CALL_EVENT_LIVE", GROUPS),
		Map.entry("CALL_TABLE_LIVE", GROUPS),
		Map.entry("GROUP_MEMBER_JOINED", GROUPS),
		Map.entry("GROUP_JOIN_REQUEST", GROUPS),
		Map.entry("GROUP_JOIN_APPROVED", GROUPS),
		Map.entry("GROUP_JOIN_REJECTED", GROUPS),
		Map.entry("GROUP_MEMBER_REMOVED", GROUPS),
		Map.entry("GROUP_OWNERSHIP_TRANSFERRED", GROUPS),
		Map.entry("GROUP_CONTENT_REMOVED", GROUPS),
		Map.entry("GROUP_STATUS_CHANGED", GROUPS),
		Map.entry("GROUP_NEW_POST", GROUPS),
		Map.entry("NEW_GROUP_COMMENT", GROUPS),
		Map.entry("NEW_GROUP_REPLY", GROUPS),
		Map.entry("NEW_BLOG_POST", GROUPS),
		Map.entry("NEW_GAME", GROUPS),
		Map.entry("NEW_COMMUNITY_PROJECT", PROJECTS),
	// Publicação em comunidade favorita (#1282): opt-in próprio, então cai em PROJECTS — o push só
	// sai para quem ligou o aviso, como nos projetos da comunidade.
	Map.entry("FAVORITE_COMMUNITY_POST", PROJECTS),
		Map.entry("JOGO_DIARIO", GROUPS),
		Map.entry("JOB_APPLICATION_STATUS", JOBS),
		Map.entry("JOB_INTERVIEW", JOBS),
		Map.entry("COMPANY_NEW_OPPORTUNITY", JOBS),
		Map.entry("SUPORTE", SYSTEM),
		Map.entry("MICROPROJETO", SYSTEM),
		Map.entry("SISTEMA", SYSTEM),
		// Lembrete da agenda: o compromisso que a própria pessoa criou ou aceitou. SYSTEM porque não
		// é convivência social (o toque de "reações e comentários" não desliga um compromisso).
		Map.entry("CALENDAR_REMINDER", SYSTEM),
		// Kinds from sibling PRs, mapped ahead so the merge order does not matter:
		// ANSWER_ACCEPTED (#336), EVENT_NEXT_OCCURRENCE (#337), STUDY_PAIR_* (#338).
		Map.entry("ANSWER_ACCEPTED", SOCIAL),
		Map.entry("EVENT_NEXT_OCCURRENCE", GROUPS),
		// Remarcação/cancelamento do evento avisa quem confirmou presença: convivência do evento,
		// mesma família do lembrete de ocorrência — desligar "grupos" silencia o aviso também.
		Map.entry("EVENT", GROUPS),
		Map.entry("STUDY_PAIR_PROPOSED", SOCIAL),
		Map.entry("STUDY_PAIR_ACTIVE", SOCIAL),
		Map.entry("STUDY_PAIR_DECLINED", SOCIAL),
		Map.entry("STUDY_PAIR_MATCHED", SOCIAL),
		Map.entry("STUDY_PAIR_CHECKIN", SOCIAL),
		Map.entry("STUDY_PAIR_ENDED", SOCIAL),
		Map.entry("STUDY_PAIR_REMINDER", SOCIAL),
	// Éroleplay: a vida da campanha (entrada, convite, comando). GROUPS porque é convivência
	// entre participantes, como a de um grupo — não é mensagem privada nem trabalho.
	Map.entry("ROLEPLAY_CAMPAIGN_MEMBER_JOINED", GROUPS),
	Map.entry("ROLEPLAY_CAMPAIGN_JOIN_REQUEST", GROUPS),
	Map.entry("ROLEPLAY_CAMPAIGN_JOIN_APPROVED", GROUPS),
	Map.entry("ROLEPLAY_CAMPAIGN_JOIN_REJECTED", GROUPS),
	Map.entry("ROLEPLAY_CAMPAIGN_INVITED", GROUPS),
	Map.entry("ROLEPLAY_CAMPAIGN_MASTERSHIP_TRANSFERRED", GROUPS),
	Map.entry("ROLEPLAY_ROLL_REQUESTED", GROUPS),
	// Colagem: alguém contribuiu (texto ou foto) na fotografia da pessoa. SOCIAL porque é a
	// convivência do feed fotográfico — mesma família de comentário e reação.
	Map.entry("COLLAGEM_COMMENTED", SOCIAL),
	// Murais: alguém colou a publicação da pessoa num mural. SOCIAL — convivência, não sistema.
	Map.entry("MURAL_CONTRIBUTED", SOCIAL),
	// Desabafos: alguém acolheu (comentou) o desabafo da pessoa. SOCIAL — convivência acolhedora,
	// mesma família de comentário; sem notificação de reação, que é só contagem.
	Map.entry("DESABAFOS_COMMENTED", SOCIAL),
	// Confessionário: alguém reagiu (comentou) à história da pessoa. SOCIAL — mesma família do
	// comentário; sem notificação de reação por emoji, que é só contagem.
	Map.entry("CONFESSIONARIO_COMMENTED", SOCIAL));

	public static NotificationCategory of(String kind) {
		return kind == null ? SYSTEM : BY_KIND.getOrDefault(kind, SYSTEM);
	}

	public static boolean isMapped(String kind) {
		return BY_KIND.containsKey(kind);
	}
}
