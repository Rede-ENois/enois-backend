# Prova do frescor do cache de perfil

A pergunta que este arquivo responde: **o TTL de 20 s do perfil público pode subir sem a pessoa ver
dado velho?** Só se a edição invalidar a entrada na hora. A resposta depende de qual chave de cache
o caminho público usa.

## O que está no código

- `ProfileService.getByUsername` guarda em `publicProfiles` com a chave `u:<username em minúsculas>`
  e `sync = true`.
- `ProfileService.getById` guarda com a chave `i:<userId>`.
- A edição (`ProfileService.update`, `ProfileAppearanceService`) chama
  `cacheInvalidator.evictAfterCommit` para `i:<id>`, `u:<novo>` e `u:<anterior>` — as três chaves.
- O perfil público aplica a tag de aniversariante **por fora** do cache (comentário no próprio
  serviço), justamente para não vazar a data no TTL.

Ou seja: a invalidação na escrita cobre as chaves que o cache usa, e o único dado que dependia do
tempo (aniversariante) já foi tirado do cache na #1056.

## Por que o teste automatizado não cobre isso

O perfil de teste define `rede.cache.*.ttl=1ms` para manter as classes independentes (comentário em
`src/test/resources/application.properties`). Com TTL de 1 ms, a entrada vence antes de a asserção
rodar, e um teste de "aqueceu → editou → derrubou" não mede nada: a entrada some sozinha.

Um teste que prove o frescor precisa de TTL longo e de um contexto próprio, o que custa um contexto
Spring inteiro (~50 s) para uma propriedade que só muda em teste. A decisão foi registrar o raciocínio
e a verificação manual em vez de criar um sexto contexto.

## Verificação manual (quando alguém for subir o TTL)

Em QA, com o TTL do perfil em 60 s:

1. Abrir `/perfil/<usuário>` de uma conta de teste e anotar o nome exibido.
2. Editar o nome nessa mesma conta e salvar.
3. Recarregar sem esperar: o nome novo tem de aparecer de imediato, em outra aba também.
4. Repetir com a foto de perfil (é o `ProfileAppearanceService` que invalida).

Se qualquer passo mostrar o valor antigo, a invalidação não cobre aquele caminho e o TTL tem de
voltar ao valor curto até a lacuna ser fechada.

## Regra para o futuro

TTL de perfil só sobe com a prova acima reproduzida e registrada na PR. Cache com chave calculada de
forma diferente da invalidação é o formato do bug da tag de aniversariante (#1056), que ficou em
produção por dois dias.