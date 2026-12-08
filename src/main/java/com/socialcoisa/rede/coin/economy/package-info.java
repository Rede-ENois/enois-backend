/**
 * Economia da faísca: Renda Básica Universal diária (RBU), taxa de transferência e o núcleo do
 * programa de recompensas de atividades (RPA).
 *
 * <p>Regras que valem em todo este pacote:</p>
 * <ul>
 *   <li>Todo valor monetário é {@code long} em milésimos de faísca (fagulhas). Nenhum cálculo em
 *   ponto flutuante.</li>
 *   <li>O ledger ({@code coin_entries}) é a fonte da verdade; o saldo é snapshot. Nenhuma regra
 *   daqui escreve saldo direto: emite pelo {@code CoinService.reward} (saída da tesouraria com
 *   ref idempotente) ou pelo lançamento de transferência.</li>
 *   <li>Toda operação é atômica (uma transação), idempotente (chave única no banco, não só
 *   checagem) e auditável (linha com origem, valor, período e política usada).</li>
 *   <li>RBU, taxa e RPA têm orçamento/política próprios. Faíscas não são infladas pela cotação
 *   aqui: os valores são fixos em faíscas.</li>
 * </ul>
 */
package com.socialcoisa.rede.coin.economy;