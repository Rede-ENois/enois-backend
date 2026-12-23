package com.socialcoisa.rede.games.application;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.games.application.port.out.GameProgressRepository;
import com.socialcoisa.rede.games.application.port.out.GameRepository;
import com.socialcoisa.rede.games.domain.Game;
import com.socialcoisa.rede.games.domain.GameProgress;
import com.socialcoisa.rede.games.domain.GameStatus;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * O progresso dos jogos vinculado à conta: trocar de aparelho ou limpar dados não perde o
 * histórico (relato do suporte que originou o épico). O estado é OPACO — o backend guarda o
 * que o jogo manda e devolve o que há; interpretação é do jogo. "Último estado vence": o PUT
 * substitui o estado inteiro, e o jogo que quiser mesclar mescla no cliente antes de mandar.
 *
 * <p>O vínculo também é visível e reversível pelo dono (#514): o jogo pede (`enois:link`), a
 * pessoa aceita, e a lista do que está vinculado pode ser consultada e desfeita. Gravar
 * progresso passa a exigir o vínculo: é ele que autoriza o jogo a guardar/ler o save da conta.
 * O vínculo é a linha de `game_progress`; o jogo vinculado sem save ainda tem o marcador `{}`,
 * que o jogo pode gravar por cima no primeiro PUT.
 */
@Service
public class GameProgressService {

	/** Teto do estado: o progresso de um jogo não é um backup de dados arbitrários. */
	private static final int MAX_STATE_LENGTH = 32_000;

	private final GameProgressRepository repository;
	private final GameRepository games;
	private final Clock clock;

	public GameProgressService(GameProgressRepository repository, GameRepository games, Clock clock) {
		this.repository = repository;
		this.games = games;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public Optional<GameProgress> find(String gameId, String userId) {
		return repository.find(gameId, userId);
	}

	/** Aceitar o vínculo: a pessoa autorizou este jogo a guardar o progresso da conta. */
	@Transactional
	public void link(String gameId, String userId) {
		Game game = jogoVivo(gameId);
		if (repository.find(gameId, userId).isEmpty()) {
			String id = "gprog_" + UUID.randomUUID().toString().replace("-", "");
			repository.save(GameProgress.start(id, gameId, userId, "{}", clock.instant()));
		}
	}

	/** Desvincular: para de guardar/ler e o jogo não recebe mais a identificação. */
	@Transactional
	public void unlink(String gameId, String userId) {
		repository.delete(gameId, userId);
	}

	/** Jogos vinculados à conta, do mais recente para o mais antigo. */
	@Transactional(readOnly = true)
	public List<Game> linked(String userId) {
		return repository.findGameIds(userId).stream()
			.map(games::findById)
			.flatMap(Optional::stream)
			.filter(game -> game.status() == GameStatus.PUBLISHED)
			.toList();
	}

	/** O jogo precisa existir e estar publicado: suspenso ou removido não recebe vínculo. */
	private Game jogoVivo(String gameId) {
		Game game = games.findById(gameId)
			.orElseThrow(() -> new ApiException(404, "GAME_NOT_FOUND", "Jogo não encontrado."));
		if (game.status() != GameStatus.PUBLISHED) {
			throw new ApiException(409, "GAME_NOT_PUBLISHED", "Só jogo publicado guarda progresso.");
		}
		return game;
	}

	/**
	 * Salva o estado inteiro (último estado vence). Um jogo sem estado algum no servidor ganha
	 * o primeiro; o estado vazio recusa — gravar nada não é gravar progresso. Só grava depois do
	 * vínculo: o PUT sozinho não cria o vínculo.
	 */
	@Transactional
	public GameProgress save(String gameId, String userId, String state) {
		if (!StringUtils.hasText(state)) {
			throw new ApiException(400, "PROGRESSO_VAZIO", "O estado do progresso está vazio.");
		}
		if (state.length() > MAX_STATE_LENGTH) {
			throw new ApiException(400, "PROGRESSO_GRANDE", "O estado do progresso passou do limite.");
		}
		jogoVivo(gameId);
		GameProgress existente = repository.find(gameId, userId)
			.orElseThrow(() -> new ApiException(409, "LINK_REQUIRED", "Vincule este jogo à sua conta para guardar o progresso."));
		return repository.save(existente.withState(state, clock.instant()));
	}
}
