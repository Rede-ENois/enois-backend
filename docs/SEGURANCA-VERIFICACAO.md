# Verificação das descobertas do pentest (Test 3)

Registro da verificação, feita no código da `qa` (2026-12-01), de cada descoberta aberta no
repositório privado `Rede-ENois/enois-security`. O objetivo é separar três coisas que estavam
misturadas: **o que já está corrigido e provado no código**, **o que depende de uma ação de
operação** (rotação de chave, limpeza de histórico) e **o que ainda é lacuna**.

A descoberta só sai da lista quando existe a linha de código que a barra. "Foi corrigido antes"
não é prova; o ponteiro abaixo é.

## Já corrigido no código (verificado agora)

| Descoberta | Onde está a barreira |
| --- | --- |
| E-01 / E-02 admin por username ou e-mail | `AdminGuard` usa `users.is_admin`; a allowlist por e-mail existe só com `rede.admin.bootstrap-enabled=true`, desligada por padrão e usada em teste |
| E-03 senha no hash de idempotência | a requisição de autenticação não entra no hash com a senha; as linhas antigas foram limpas na V171 |
| E-19 token de sessão em claro | `AuthSessionPersistenceAdapter` guarda `Hashes.sha256Hex(token)` no acesso e no refresh |
| E-07 / E-23 `javascript:` em links | `SafeHtml` fixa o protocolo do `href` em `http`, `https` e `mailto` |
| E-22 escape de CSS no `SafeHtml` | comentários de CSS removidos e escapes decodificados antes do filtro de `style` |
| E-21 / E-41 tipo declarado pelo cliente | allowlist de tipo por finalidade em `MediaService` (`MEDIA_TYPE_NOT_ALLOWED`) |
| E-32 curinga de `LIKE` | toda entrada de usuário passa por `LikePattern` (31 usos) |
| E-28 / E-29 token na URL e em `localStorage` | os tokens saem em cookie `HttpOnly` (`AuthCookieAdvice`); o corpo JSON não os carrega |
| E-08 ZIP bomb no LinkedIn | teto de bytes descompactados (`rede.import.linkedin.max-uncompressed-bytes`) conferido na leitura |
| E-16 conversa fura o bloqueio | `ConversationReachPolicy` consulta `BlockedUsersReader` antes de criar a conversa |
| E-13 / E-14 enumeração de conta | hash descartável para conta inexistente (`dummyPasswordHash`), com o mesmo custo do caminho real |
| E-18 migração de `known_devices` | `V136__known_devices.sql`, aplicada na subida |
| E-20 / E-40 HTML em e-mail | corpo montado pelo escape único dos construtores de e-mail |
| E-06 padrão da chave Giphy | a chave vem de `rede.gifs.giphy-key` sem valor padrão no código |
| E-17 contêiner do front como root | imagem copia só a saída do build e roda sem root |

## Depende de operação (não é código)

| Descoberta | Ação | Quem |
| --- | --- | --- |
| E-05 segredo no manifesto do GitOps | rotacionar o secret do LinkedIn e a chave de criptografia, limpar o histórico do repositório de GitOps e passar a referenciar por `secretKeyRef` | operação do cluster |
| E-06 chave Giphy antes exposta | revogar a chave no provedor e gerar outra | dono das chaves |
| E-50 ImageKit como storage padrão | decidir se continua como destino de mídia legada após a migração para o S3 | mantenedores |

O deploy deixou de escrever o manifesto no GitOps; a rotação continua necessária porque o valor
esteve no histórico.

## Lacunas que continuam abertas

| Descoberta | O que falta |
| --- | --- |
| E-08 variante de ZIP bomb por razão de compressão | o teto de bytes cobre o tamanho, não a razão: um arquivo pequeno pode expandir até o teto. Falta um limite de taxa de expansão por entrada. |
| E-39 lista de senhas comuns | a lista embarcada cobre o cadastro; falta a mesma verificação na troca de senha por administrador. |

As duas lacunas são pequenas e ficam para PR próprio, com teste que reproduz o caso.

## Como isso é mantido daqui para frente

Descoberta nova entra neste arquivo com a linha de código que a barra ou com a ação de operação
pendente. O repositório de segurança guarda o relatório; este documento guarda o estado do código.