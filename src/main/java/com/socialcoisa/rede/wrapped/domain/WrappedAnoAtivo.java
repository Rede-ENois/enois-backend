package com.socialcoisa.rede.wrapped.domain;

import java.util.List;

/**
 * O mapa de dias do ano: quantos fatos a conta teve em cada dia de 01/01 a 31/12. A view desenha o
 * calendário como um gráfico de calor; os dias sem nada vêm zerados.
 *
 * @param diasAtivos dias com pelo menos um fato
 * @param maiorDia   o maior número de fatos num dia só (a escala do gráfico)
 * @param porDia     contagens na ordem dos dias do ano (posição 0 = 1º de janeiro) — o ano bissexto
 *                   tem 366 posições
 */

public record WrappedAnoAtivo(int diasAtivos, int maiorDia, List<Integer> porDia) {
}
