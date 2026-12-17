#!/usr/bin/env node
// Importação e exportação da mídia do Énóis entre buckets S3 (AWS, b7cloud, R2, MinIO, OVH…).
//
//   node scripts/midia-s3.mjs exportar  --destino=arquivo.tar [--prefixo=uploads/]
//   node scripts/midia-s3.mjs importar  --origem=arquivo.tar [--simular]
//   node scripts/midia-s3.mjs espelhar  [--simular]
//   node scripts/midia-s3.mjs conferir
//   node scripts/midia-s3.mjs ajuda
//
// Por que por CHAVE: o banco guarda o endereço de cada objeto (docs/MIDIA-S3.md) e o endereço é o
// host + a chave (`uploads/media_<id>/...`). Mudar de nuvem = copiar os objetos com as mesmas chaves
// e, no cutover, trocar só o host. Nada aqui depende do provedor: fala S3 e pronto.
//
// Credencial SEMPRE por ambiente, nunca por argumento (argumento aparece em `ps` e no histórico).
// Um bucket só: MIDIA_S3_BUCKET, MIDIA_S3_REGION, MIDIA_S3_ENDPOINT (vazio = AWS),
//   MIDIA_S3_FORCE_PATH_STYLE, AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY.
// Dois buckets: MIDIA_S3_ORIGEM_* e MIDIA_S3_DESTINO_* (BUCKET/REGION/ENDPOINT/FORCE_PATH_STYLE) com
//   S3_ORIGEM_ACCESS_KEY_ID/S3_ORIGEM_SECRET_ACCESS_KEY e S3_DESTINO_* para as credenciais.
//
// O transporte é o AWS CLI (o runner e a máquina portátil já têm); este arquivo não puxa
// dependência nova para o backend só por causa da migração.

import { createHash } from "node:crypto";
import { createReadStream, existsSync, mkdirSync, readFileSync, statSync, writeFileSync, rmSync } from "node:fs";
import { execFileSync } from "node:child_process";

const AJUDA = `Uso: node scripts/midia-s3.mjs <comando> [opções]

Comandos:
  exportar  --destino=arquivo.tar [--prefixo=uploads/]   baixa o bucket para um tar com MANIFESTO
  importar  --origem=arquivo.tar [--simular]             sobe o tar de volta (idempotente e conferido)
  espelhar  [--simular]                                  copia objeto a objeto entre dois buckets
  conferir                                               compara chave e tamanho dos dois buckets
  ajuda

Ambiente (um bucket só):
  MIDIA_S3_BUCKET (obrigatória), MIDIA_S3_REGION (padrão us-east-1), MIDIA_S3_ENDPOINT (vazio = AWS),
  MIDIA_S3_FORCE_PATH_STYLE (false), AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY.

Ambiente (dois buckets): MIDIA_S3_ORIGEM_BUCKET/..._REGION/..._ENDPOINT/..._FORCE_PATH_STYLE e
  MIDIA_S3_DESTINO_... iguais; credenciais em S3_ORIGEM_ACCESS_KEY_ID/S3_ORIGEM_SECRET_ACCESS_KEY e
  S3_DESTINO_ACCESS_KEY_ID/S3_DESTINO_SECRET_ACCESS_KEY.

O MANIFESTO.json do tar lista chave, tamanho e sha256 de cada objeto; importação, espelho e
conferência só terminam com "conferido" quando o destino bate. Nada imprime credencial.`;

const arg = (nome, padrao = null) => {
  const a = process.argv.slice(2).find((x) => x.startsWith(`--${nome}=`));
  return a ? a.slice(nome.length + 3) : padrao;
};
const flag = (nome) => process.argv.slice(2).includes(`--${nome}`);
const comando = process.argv[2] ?? "ajuda";
const falha = (msg) => { console.error(`ERRO: ${msg}`); process.exit(1); };

function configura(papel, sufixo) {
  const p = sufixo ? `${sufixo}_` : "";
  const c = sufixo ? `S3_${sufixo}_` : "AWS_";
  const cfg = {
    papel,
    bucket: process.env[`MIDIA_S3_${p}BUCKET`] ?? process.env.MIDIA_S3_BUCKET,
    region: process.env[`MIDIA_S3_${p}REGION`] ?? process.env.MIDIA_S3_REGION ?? "us-east-1",
    endpoint: process.env[`MIDIA_S3_${p}ENDPOINT`] ?? process.env.MIDIA_S3_ENDPOINT ?? "",
    pathStyle: (process.env[`MIDIA_S3_${p}FORCE_PATH_STYLE`] ?? process.env.MIDIA_S3_FORCE_PATH_STYLE ?? "false").toLowerCase() === "true",
    accessKeyId: process.env[`${c}ACCESS_KEY_ID`] ?? (sufixo ? undefined : process.env.AWS_ACCESS_KEY_ID),
    secretAccessKey: process.env[`${c}SECRET_ACCESS_KEY`] ?? (sufixo ? undefined : process.env.AWS_SECRET_ACCESS_KEY),
  };
  if (!cfg.bucket || !cfg.accessKeyId || !cfg.secretAccessKey) {
    falha(`${papel}: faltam MIDIA_S3_${p}BUCKET, ${c}ACCESS_KEY_ID ou ${c}SECRET_ACCESS_KEY no ambiente`);
  }
  return cfg;
}
// Comandos de um bucket só (exportar/importar) usam as variáveis sem sufixo; os de dois buckets
// (espelhar/conferir) usam ORIGEM_/DESTINO_. Assim cada comando pede só o ambiente que usa.
const UM_BUCKET = new Set(["exportar", "importar"]);
const origemCfg = () => configura("origem", UM_BUCKET.has(comando) ? "" : "ORIGEM");
const destinoCfg = () => configura("destino", UM_BUCKET.has(comando) ? "" : "DESTINO");
const prefixoCfg = () => (arg("prefixo", "uploads/") ?? "").replace(/^\//, "");

// Um único caminho de chamada ao AWS CLI. Sem profile nem token herdado do shell: o alvo é o que
// está no ambiente desta execução. `destino`/`saida` são para download e upload de bytes.
function awsCli(cfg, args, { comStream = false, silencioso = false } = {}) {
  const env = {
    ...process.env,
    AWS_ACCESS_KEY_ID: cfg.accessKeyId,
    AWS_SECRET_ACCESS_KEY: cfg.secretAccessKey,
    AWS_DEFAULT_REGION: cfg.region,
    AWS_REGION: cfg.region,
  };
  for (const k of ["AWS_PROFILE", "AWS_SESSION_TOKEN", "AWS_WEB_IDENTITY_TOKEN_FILE", "AWS_CONTAINER_CREDENTIALS_FULL_URI", "AWS_CONTAINER_CREDENTIALS_RELATIVE_URI"]) delete env[k];
  const extra = cfg.endpoint ? ["--endpoint-url", cfg.endpoint] : [];
  return execFileSync("aws", ["s3api", ...args, ...extra], {
    env,
    stdio: comStream ? ["ignore", "inherit", "inherit"] : ["ignore", "pipe", silencioso ? "ignore" : "inherit"],
    encoding: comStream ? undefined : "utf8",
    maxBuffer: 128 * 1024 * 1024,
  });
}
const awsJson = (cfg, args) => {
  const s = awsCli(cfg, [...args, "--output", "json"]);
  return s && s.trim() ? JSON.parse(s) : {};
};
function* objetos(cfg, prefixo) {
  let token;
  do {
    const args = ["list-objects-v2", "--bucket", cfg.bucket, "--max-keys", "1000"];
    if (prefixo) args.push("--prefix", prefixo);
    if (token) args.push("--continuation-token", token);
    const r = awsJson(cfg, args);
    for (const o of r.Contents ?? []) if (!o.Key.endsWith("/")) yield o;
    token = r.IsTruncated ? r.NextContinuationToken : undefined;
  } while (token);
}
const baixa = (cfg, chave, local) => awsCli(cfg, ["get-object", "--bucket", cfg.bucket, "--key", chave, local], { comStream: true });
// 404 no head-object é resposta normal ("ainda não existe"); por isso o stderr fica silencioso.
const head = (cfg, chave) => {
  try {
    return JSON.parse(awsCli(cfg, ["head-object", "--bucket", cfg.bucket, "--key", chave, "--output", "json"], { silencioso: true }));
  } catch {
    return null;
  }
};
const shaArquivo = (caminho) => new Promise((ok, erro) => {
  const h = createHash("sha256");
  createReadStream(caminho).on("data", (c) => h.update(c)).on("end", () => ok(h.digest("hex"))).on("error", erro);
});
const mb = (n) => `${(Number(n) / 1024 / 1024).toFixed(1)} MB`;

const TIPOS = {
  png: "image/png", jpg: "image/jpeg", jpeg: "image/jpeg", webp: "image/webp", gif: "image/gif", svg: "image/svg+xml",
  avif: "image/avif", heic: "image/heic", mp4: "video/mp4", webm: "video/webm", mov: "video/quicktime",
  mp3: "audio/mpeg", ogg: "audio/ogg", wav: "audio/wav", pdf: "application/pdf",
};
const tipoDe = (chave) => TIPOS[(chave.toLowerCase().match(/\.([a-z0-9]+)$/) ?? [])[1]] ?? "application/octet-stream";

// Sobe o arquivo e grava o sha256 no metadado, que é o que deixa o re-envio pular o que já está igual.
function envia(cfg, chave, local, sha256) {
  const tipo = tipoDe(chave);
  awsCli(cfg, ["put-object", "--bucket", cfg.bucket, "--key", chave, "--body", local, "--content-type", tipo, "--output", "json"]);
  awsCli(cfg, ["copy-object", "--bucket", cfg.bucket, "--key", chave, "--copy-source", `${cfg.bucket}/${chave}`,
    "--metadata", `sha256=${sha256}`, "--metadata-directive", "REPLACE", "--content-type", tipo, "--output", "json"]);
}

async function exportar() {
  const destino = arg("destino");
  if (!destino) falha("informe --destino=arquivo.tar");
  const cfg = origemCfg();
  const prefixo = prefixoCfg();
  const pasta = `/tmp/midia-s3-export-${process.pid}`;
  mkdirSync(pasta, { recursive: true });
  const lista = [];
  let total = 0;
  try {
    for (const o of objetos(cfg, prefixo)) {
      const local = `${pasta}/${lista.length}.bin`;
      baixa(cfg, o.Key, local);
      const tamanho = statSync(local).size;
      const sha256 = await shaArquivo(local);
      lista.push({ chave: o.Key, tamanho, sha256, arquivo: `${lista.length}.bin` });
      total += tamanho;
      if (lista.length % 100 === 0) console.log(`  ... ${lista.length} objetos, ${mb(total)}`);
    }
    writeFileSync(`${pasta}/MANIFESTO.json`, JSON.stringify({ bucket: cfg.bucket, endpoint: cfg.endpoint, prefixo, geradoEm: new Date().toISOString(), total, objetos: lista }, null, 1));
    execFileSync("tar", ["-C", pasta, "-cf", destino, "."], { stdio: "inherit" });
  } finally {
    rmSync(pasta, { recursive: true, force: true });
  }
  const shaTar = await shaArquivo(destino);
  writeFileSync(`${destino}.sha256`, `${shaTar}  ${destino}\n`);
  console.log(`Exportados ${lista.length} objetos (${mb(total)}) de ${cfg.bucket}/${prefixo} em ${destino}`);
  console.log(`sha256: ${shaTar}`);
  console.log("Cifre antes de mover: age -r <chave-publica> -o arquivo.tar.age arquivo.tar (ver runbook).");
}

async function conferirArquivo(tar) {
  const cfg = destinoCfg();
  const pasta = `/tmp/midia-s3-confer-${process.pid}`;
  mkdirSync(pasta, { recursive: true });
  try {
    execFileSync("tar", ["-C", pasta, "-xf", tar, "./MANIFESTO.json"], { stdio: "inherit" });
    const m = JSON.parse(readFileSync(`${pasta}/MANIFESTO.json`, "utf8"));
    let ruins = 0;
    for (const o of m.objetos) {
      const h = head(cfg, o.chave);
      if (!h || Number(h.ContentLength) !== o.tamanho || h.Metadata?.sha256 !== o.sha256) {
        ruins += 1;
        console.error(`  ${h ? "DIFERENTE" : "AUSENTE"}: ${o.chave}`);
      }
    }
    if (ruins) falha(`${ruins} objeto(s) não conferem em ${cfg.bucket}`);
    console.log(`Conferido: ${m.objetos.length} objetos com o mesmo tamanho e sha256 em ${cfg.bucket}.`);
    return true;
  } finally {
    rmSync(pasta, { recursive: true, force: true });
  }
}

async function importar() {
  const tar = arg("origem");
  if (!tar || !existsSync(tar)) falha(`arquivo não encontrado: ${tar}`);
  const simular = flag("simular");
  const cfg = destinoCfg();
  const pasta = `/tmp/midia-s3-import-${process.pid}`;
  mkdirSync(pasta, { recursive: true });
  let subidos = 0;
  let iguais = 0;
  const erros = [];
  try {
    execFileSync("tar", ["-C", pasta, "-xf", tar], { stdio: "inherit" });
    const m = JSON.parse(readFileSync(`${pasta}/MANIFESTO.json`, "utf8"));
    for (const o of m.objetos) {
      const local = `${pasta}/${o.arquivo}`;
      const sha = await shaArquivo(local);
      if (statSync(local).size !== o.tamanho || sha !== o.sha256) { erros.push(`${o.chave}: arquivo do tar não confere`); continue; }
      const h = head(cfg, o.chave);
      if (h && Number(h.ContentLength) === o.tamanho && h.Metadata?.sha256 === o.sha256) { iguais += 1; continue; }
      if (simular) { subidos += 1; continue; }
      envia(cfg, o.chave, local, o.sha256);
      subidos += 1;
      if (subidos % 100 === 0) console.log(`  ... ${subidos} subido(s)`);
    }
  } finally {
    rmSync(pasta, { recursive: true, force: true });
  }
  console.log(`${simular ? "Simulação: " : ""}${subidos} objeto(s) ${simular ? "a subir" : "subido(s)"}, ${iguais} já igual(is), ${erros.length} erro(s).`);
  for (const e of erros.slice(0, 20)) console.error(`  ${e}`);
  if (erros.length) process.exit(1);
  if (!simular) await conferirArquivo(tar);
}

async function conferirBuckets() {
  const src = origemCfg();
  const dst = destinoCfg();
  const prefixo = prefixoCfg();
  const chaves = new Map();
  for (const o of objetos(src, prefixo)) chaves.set(o.Key, Number(o.Size));
  let ruins = 0;
  for (const o of objetos(dst, prefixo)) {
    if (!chaves.has(o.Key)) { ruins += 1; console.error(`  SÓ NO DESTINO: ${o.Key}`); continue; }
    if (chaves.get(o.Key) !== Number(o.Size)) { ruins += 1; console.error(`  TAMANHO DIFERENTE: ${o.Key}`); }
    chaves.delete(o.Key);
  }
  for (const k of chaves.keys()) { ruins += 1; console.error(`  FALTA NO DESTINO: ${k}`); }
  if (ruins) falha(`${ruins} diferença(s) entre ${src.bucket} e ${dst.bucket}`);
  console.log(`Conferido: ${src.bucket} e ${dst.bucket} têm as mesmas chaves com os mesmos tamanhos.`);
}

async function espelhar() {
  const simular = flag("simular");
  const prefixo = prefixoCfg();
  const src = origemCfg();
  const dst = destinoCfg();
  let copiados = 0;
  let vistos = 0;
  const pasta = `/tmp/midia-s3-espelho-${process.pid}`;
  mkdirSync(pasta, { recursive: true });
  try {
    for (const o of objetos(src, prefixo)) {
      vistos += 1;
      const h = head(dst, o.Key);
      // Tamanho igual já serve de corte: um objeto no Énóis nunca muda de conteúdo (a chave é por
      // upload). O sha256 confere no final; divergência aparece em `conferir`.
      if (h && Number(h.ContentLength) === Number(o.Size)) continue;
      if (simular) { copiados += 1; continue; }
      const local = `${pasta}/${process.pid}.bin`;
      baixa(src, o.Key, local);
      envia(dst, o.Key, local, await shaArquivo(local));
      rmSync(local, { force: true });
      copiados += 1;
      if (copiados % 100 === 0) console.log(`  ... ${copiados} copiado(s) de ${vistos} visto(s)`);
    }
  } finally {
    rmSync(pasta, { recursive: true, force: true });
  }
  console.log(`${simular ? "Simulação: " : ""}${copiados} objeto(s) ${simular ? "a copiar" : "copiado(s)"} de ${vistos} em ${src.bucket}.`);
  if (!simular) await conferirBuckets();
}

try {
  switch (comando) {
    case "exportar": await exportar(); break;
    case "importar": await importar(); break;
    case "espelhar": await espelhar(); break;
    case "conferir": await conferirBuckets(); break;
    case "ajuda": case "--help": case "-h": console.log(AJUDA); break;
    default:
      console.error(`comando desconhecido: ${comando}\n`);
      console.log(AJUDA);
      process.exit(1);
  }
} catch (e) {
  console.error(`ERRO: ${e.message}`);
  process.exit(1);
}
