package com.socialcoisa.rede.dailygames.blocks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BlocksEngineTest {
    @Test void softDropIsAPlayedTickAndReplayIsDeterministic() {
        // O cliente manda SOFT_DROP a cada tick da partida; a gravidade dele roda no próprio tick,
        // não dentro da tecla — no servidor a tecla é espera (#1357).
        var initial = BlocksEngine.replay(42, 10, List.of());
        var dropped = BlocksEngine.replay(42, 10, List.of(BlocksEngine.Action.SOFT_DROP));
        assertThat(dropped.activeCells()).isEqualTo(initial.activeCells());
        assertThat(dropped.elapsedTicks()).isEqualTo(initial.elapsedTicks() + 1);
        assertThat(BlocksEngine.replay(42, 10, List.of(BlocksEngine.Action.SOFT_DROP))).isEqualTo(dropped);
        assertThat(dropped.activeCells()).hasSize(4);
        assertThat(dropped.nextCells()).hasSize(4);
        assertThat(dropped.rulesVersion()).isEqualTo(BlocksEngine.RULES_VERSION);
    }
    @Test void theSameActionsGiveTheSameBoardNoMatterWhenTheyArrive() {
        // Every piece is steered right and hard-dropped: the replay is the action sequence alone,
        // with no clock in between (issue #1357).
        List<BlocksEngine.Action> actions = new ArrayList<>();
        BlocksEngine.Result result;
        do {
            actions.add(BlocksEngine.Action.RIGHT);
            actions.add(BlocksEngine.Action.HARD_DROP);
            result = BlocksEngine.replay(7, 100, actions);
        } while (result.status() == BlocksEngine.Status.PLAYING && actions.size() < 60);
        assertThat(result.status()).isNotEqualTo(BlocksEngine.Status.PLAYING);
        assertThat(BlocksEngine.replay(7, 100, List.copyOf(actions))).isEqualTo(result);
    }
    @Test void hardDropsEventuallyLoseAndValidate() {
        List<BlocksEngine.Action> actions = new ArrayList<>();
        BlocksEngine.Result result;
        do {
            actions.add(BlocksEngine.Action.HARD_DROP);
            result = BlocksEngine.replay(9, 100, actions);
        } while (result.status() == BlocksEngine.Status.PLAYING && actions.size() < 30);
        assertThat(result.status()).isEqualTo(BlocksEngine.Status.LOST);
        assertThat(result.activeCells()).isEmpty();
        assertThat(BlocksEngine.validateCompleted(9, 100, actions)).isEqualTo(result);
        actions.add(BlocksEngine.Action.WAIT);
        var afterEnd = BlocksEngine.replay(9, 100, actions);
        assertThat(afterEnd.status()).isEqualTo(BlocksEngine.Status.LOST);
        assertThat(afterEnd.board()).isEqualTo(result.board());
        assertThat(afterEnd.score()).isEqualTo(result.score());
    }
    @Test void rejectsIncompleteAndInvalidInput() {
        assertThatIllegalArgumentException().isThrownBy(() -> BlocksEngine.validateCompleted(1, 10, List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> BlocksEngine.replay(1, 0, List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> BlocksEngine.replay(1, 1, null));
        assertThatIllegalArgumentException().isThrownBy(() -> BlocksEngine.replay(1, 1,
            java.util.Collections.nCopies(BlocksEngine.MAX_ACTIONS + 1, BlocksEngine.Action.WAIT)));
        assertThatIllegalArgumentException().isThrownBy(() -> BlocksEngine.replay(1, 1,
            java.util.Arrays.asList(BlocksEngine.Action.LEFT, null)));
    }
    @Test void blockedMovementDoesNotLeaveBoard() {
        var actions = new ArrayList<BlocksEngine.Action>();
        for (int i = 0; i < 15; i++) actions.add(BlocksEngine.Action.LEFT);
        var result = BlocksEngine.replay(22, 10, actions);
        assertThat(result.activeCells()).allSatisfy(cell -> assertThat(cell.x()).isBetween(0, 9));
    }
}