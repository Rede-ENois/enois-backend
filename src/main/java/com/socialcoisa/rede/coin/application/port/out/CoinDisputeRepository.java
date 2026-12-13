package com.socialcoisa.rede.coin.application.port.out;

import java.util.List;
import java.util.Optional;

import com.socialcoisa.rede.coin.domain.CoinDispute;

public interface CoinDisputeRepository {

	CoinDispute save(CoinDispute dispute);

	Optional<CoinDispute> findById(String id);

	/** A contestação travada até o fim da transação: a decisão lê o estado sob o lock. */
	Optional<CoinDispute> lockById(String id);

	boolean existsByEntryRef(String entryRef);

	/** Pendentes, mais antigas primeiro (a fila da moderação). */
	List<CoinDispute> findPending(int limit);

	List<CoinDispute> findBySender(String senderId);

	/** Contestações RECEBIDAS por uma conta (quando ela foi o receptor), mais recentes primeiro. */
	List<CoinDispute> findByReceiver(String receiverId);
}
