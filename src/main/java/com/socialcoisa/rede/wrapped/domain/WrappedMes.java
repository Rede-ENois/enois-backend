package com.socialcoisa.rede.wrapped.domain;

/**
 * A atividade de UM mês na vida da conta: tudo o que ela fez ou recebeu. O ritmo do ano
 * ({@link WrappedRitmo#porMes()}) soma só os fatos da própria conta; este é o contrário — olha a
 * conta inteira, inclusive o que outras pessoas fizeram nela. 12 posições (janeiro a dezembro).
 */
public record WrappedMes(int total, int publicacoes, int comentarios, int recebidas, int feitas) {
}
