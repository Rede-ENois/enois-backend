package com.socialcoisa.rede.games.application.port.out;

import java.util.List;
import java.util.Optional;

import com.socialcoisa.rede.games.domain.GameProgress;

public interface GameProgressRepository {

	GameProgress save(GameProgress progress);

	Optional<GameProgress> find(String gameId, String userId);

	/** Desfaz o vínculo: o progresso guardado daquele jogo para aquela conta some. */
	void delete(String gameId, String userId);

	/** Jogos com progresso (vinculados) de uma conta, do mais recente para o mais antigo. */
	List<String> findGameIds(String userId);

	/** O jogo foi excluído: o progresso/vínculo dele vai junto. */
	void deleteByGame(String gameId);
}
