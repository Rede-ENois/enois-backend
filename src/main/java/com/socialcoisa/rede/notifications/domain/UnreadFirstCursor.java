package com.socialcoisa.rede.notifications.domain;

import java.time.Instant;
import java.util.Optional;

/**
 * Onde a página anterior parou na lista com os não lidos primeiro: a seção, o instante e o id do
 * último aviso lido do banco, copiados no momento da entrega. A página seguinte pede o que vem
 * depois desses valores, mesmo que o aviso tenha mudado de seção desde então.
 */
public record UnreadFirstCursor(boolean read, Instant createdAt, String id) {

	/** O número da seção é a ordem dela na lista: os não lidos vêm antes dos lidos. */
	public static final int UNREAD_SECTION = 0;
	public static final int READ_SECTION = 1;

	public static UnreadFirstCursor after(Notification last) {
		return new UnreadFirstCursor(last.isRead(), last.createdAt(), last.id());
	}

	/** Seção fora das duas conhecidas não vira cursor; quem chama decide o erro. */
	public static Optional<UnreadFirstCursor> ofSection(int section, Instant createdAt, String id) {
		return switch (section) {
			case UNREAD_SECTION -> Optional.of(new UnreadFirstCursor(false, createdAt, id));
			case READ_SECTION -> Optional.of(new UnreadFirstCursor(true, createdAt, id));
			default -> Optional.empty();
		};
	}

	public int section() {
		return read ? READ_SECTION : UNREAD_SECTION;
	}
}
