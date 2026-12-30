package com.socialcoisa.rede.doacoes.application.port.out;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.socialcoisa.rede.doacoes.domain.Doacao;
import com.socialcoisa.rede.doacoes.domain.DoacaoStatus;

public interface DoacaoRepository {

	Doacao save(Doacao doacao);

	Optional<Doacao> findById(String id);

	/** Doação aberta ligada a um chamado de suporte (o lock fica no adaptador para a aprovação ser única). */
	Optional<Doacao> findBySupportTicketId(String supportTicketId);

	/** A doação aberta da pessoa, se existir (uma por vez: o QR novo aposenta o anterior). */
	Optional<Doacao> findOpenByUser(String userId);

	List<Doacao> byUser(String userId);

	List<Doacao> byStatus(DoacaoStatus status, int offset, int limit);

	long countByStatus(DoacaoStatus status);

	/** Quantas doações daquele status têm aquela origem. O resumo público desconta a MANUAL. */
	long countByStatusAndOrigem(DoacaoStatus status, DoacaoStatus.Origem origem);

	/** Se algum destes identificadores de pix já confirmou uma doação (para barrar comprovante repetido). */
	boolean anyPixIdUsed(Collection<String> pixIds);

	/** Quem, entre estes ids, tem doação confirmada — para carimbar o selo nas projeções. */
	Set<String> confirmedUserIds(Collection<String> userIds);
}
