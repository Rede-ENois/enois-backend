# LibreTranslate na enois-node3

Motor de tradução dos posts do Énóis. Roda uma instância só, compartilhada pelos backends de QA e
de produção, porque o modelo é pequeno mas carrega vários arquivos e o host de QA não precisa de
outra cópia.

## Arquitetura

- **Host:** `enois-node3` (endpoint `12` no Portainer), o mesmo da stack `epapo-prod` e do Traefik
  de borda.
- **Contêiner:** `enois-libretranslate`, imagem fixa `libretranslate/libretranslate:v1.11.0`,
  `LT_LOAD_ONLY=pt,en,es`, `LT_DISABLE_WEB_UI=true`, `LT_THREADS=1`, limite de 2 GiB de RAM.
- **Volume:** `enois-libretranslate-models` em `/home/libretranslate/.local` (os modelos Argos
  ficam aqui entre reinícios).
- **Rede:** `epapo-prod_epapo`, alias `libretranslate`. O contêiner **não publica porta** no host.
- **Rota:** o Traefik de borda da node3 encaminha
  `https://meet.enois.ia.br/libretranslate/*` para `http://libretranslate:5000/*`, terminando TLS
  com o certificado Let's Encrypt de `meet.enois.ia.br` e removendo o prefixo.
- **Acesso:** o middleware `enois-traducao-allow` só aceita os IPs de saída dos backends —
  `154.12.230.222` (QA, `docker-prod4`) e `13.140.233.25` (produção, `enois-node2`). O navegador
  nunca fala com este serviço; só o backend, que já tem a URL configurada.

## Implantação

1. Suba o serviço na node3 com o `docker-compose.yml` desta pasta (stack/arquivo no Portainer
   endpoint 12 ou `docker compose up -d` na própria node3).
2. Copie `traefik-dynamic.yml` para `/opt/epapo-edge-traefik/dynamic/libretranslate.yml` (o
   diretório já é montado em `/etc/traefik/dynamic` no `epapo-edge-traefik`). O arquivo fica
   separado do `dynamic.yml` do Epapo para não misturar as stacks; o Traefik lê o diretório
   inteiro e recarrega sozinho.
3. Confira que o roteador `enois-traducao` apareceu e que uma tradução responde `200` **de dentro
   da QA e da produção**:

   ```bash
   curl -4 -sS https://meet.enois.ia.br/libretranslate/translate \
     -H 'Content-Type: application/json' \
     -d '{"q":"Olá mundo","source":"pt","target":"en","format":"text"}'
   # {"translatedText":"Hello world"}
   ```

   De qualquer outra origem a resposta correta é `403` do allowlist.
4. No backend, os deploys de QA e de produção já definem
   `REDE_TRADUCAO_ENABLED=true` e
   `LIBRETRANSLATE_URL=https://meet.enois.ia.br/libretranslate` no
   `.github/workflows/build-and-push.yml`.

## Operação

- O primeiro pedido com o volume vazio baixa o modelo do idioma; pode levar mais que o timeout
  padrão de 20 s. Depois disso o volume guarda os modelos.
- O endpoint público de tradução do app é `POST /api/feed/posts/{postId}/translations`; limites,
  cache e proteção de blocos de código estão em [`docs/TRADUCAO.md`](../../docs/TRADUCAO.md).
- Uma instância atende os dois ambientes; por isso o `LT_THREADS=1` e o limite de memória são
  deliberados para conviver com o Epapo na mesma máquina.
