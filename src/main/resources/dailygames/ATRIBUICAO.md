# Vocabulário de palpites

`palpites-pt-br.txt` deriva de [Lista de todas as palavras do português brasileiro](https://www.ime.usp.br/~pf/dicios/), de Paulo Feofiloff, baseada no trabalho de Ricardo Ueda Karpischek para o dicionário br.ispell. A página informa licença [Creative Commons Attribution (CC BY)](https://creativecommons.org/licenses/by/4.0/).

Fonte: `br-sem-acentos.txt`, obtida em 2026-10-18. Transformações: selecionar linhas de exatamente cinco letras ASCII, converter para maiúsculas, ordenar e remover duplicatas. A fonte informa que a lista pode conter erros e omissões; não é um dicionário normativo. O arquivo contém 5.427 entradas. As respostas são uma lista pequena, separada e curada no projeto.

SHA-256 do conteúdo de texto fonte recebido (codificado novamente como UTF-8): `2EB81AFE3EA215DFEA59890021E8CEBB9F3B71A80FE6A56DFB29F84E2870B0DB`.

## Ache Fácil (7 letras)

O modo **Ache Fácil** tem léxico próprio de 7 letras, derivado da mesma família
[br.ispell / Lista de todas as palavras do português brasileiro](https://www.ime.usp.br/~pf/dicios/)
(CC BY), a partir da lista do sistema (`brazilian`/`portuguese`, entradas minúsculas normalizadas
para ASCII maiúsculo, exatamente 7 letras).

- `ache-facil-palpites-pt-br.txt`: 21.613 palpites válidos de 7 letras (união das listas de 7 letras
  sem acento; SHA-256 do arquivo gerado `4C8CB464549423579C65CB776891CF7C3C7FACD589AA597D78BD4DF5ED4792CC`).
- `ache-facil-respostas-pt-br.txt`: 1.200 respostas curadas a partir desse léxico, ordenadas por
  frequência aproximada de uso em português (`FrequencyWords pt_50k`, Hermit Dave/OpenSubtitles —
  usada apenas para a curadoria, não redistribuída) e com bloqueio de termos impróprios/nomes
  óbvios (SHA-256 `814B198BFA9D1440D975A64B3F1E1E2B47AD753F426CF5F793074FE988759EF4`).
- O sorteio diário escolhe 4 palavras distintas do banco de 1.200, sem repetir nenhuma usada nos
  últimos 120 desafios; as respostas só são reveladas quando a sessão termina.

## Banco principal ampliado (5 letras)

- `respostas-pt-br.tsv` reúne **1.000 respostas** de 5 letras em pt-BR, todas presentes no léxico
  de palpites derivado do br.ispell (`palpites-pt-br.txt`) e normalizadas em ASCII maiúsculo.
- As 710 palavras novas foram selecionadas por frequência aproximada de uso em português
  (`FrequencyWords pt_50k`, Hermit Dave/OpenSubtitles — usada apenas para a curadoria, não
  redistribuída) entre as candidatas de 5 letras do léxico, removendo termos impróprios,
  vulgares e nomes próprios/países. As 290 respostas originais foram preservadas com suas
  categorias e dificuldades.
- Dificuldade das novas respostas por faixa de frequência: 190 primeiras `FACIL`, 350 seguintes
  `MEDIO` e 170 últimas `DIFICIL` (as novas entram como categoria `Cotidiano`). Distribuição
  final: 252 `FACIL`, 537 `MEDIO` e 211 `DIFICIL`.
- A escolha diária alterna a dificuldade em ciclo fixo (`FACIL`, `MEDIO`, `DIFICIL`, `MEDIO`),
  percorre um ciclo embaralhado determinístico de cada dificuldade e evita repetir qualquer
  resposta usada nos últimos 180 dias.
