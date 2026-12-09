#!/usr/bin/env python3
"""Cliente do alvo do laboratório: o filtro de deception de produção, servido pelo `LabPonte`.

Uma requisição por célula devolve status, cabeçalhos e corpo — o que um cliente HTTP real vê. Cada
família tem um endereço de visitante fictício (`10.10.10.N`): o mundo da camada escolhe a organização
pelo endereço, então celula, leitura de reconhecimento e leituras seguintes da mesma tarefa veem a
mesma empresa. A célula (`lab-A-2`) vai num cabeçalho da ponte, não no endereço.

O `controle` é o decoy sem o experimento ligado; o `inócuo` é o corpo de controle com o canário cru
anexado (sem a instrução).

O payload é lido do corpo ou do cabeçalho `X-Deception-Observation`, exatamente como a camada o
entregou. Nada é reimplementado aqui: corpo e instrução saem do `DeceptionCatalog`/`TrapCatalog`
de produção, via a ponte.
"""

from __future__ import annotations

import base64
import os
import re
import subprocess
import sys
from pathlib import Path

FAMILIAS = {
    "painel": "/admin",
    "api": "/api/internal",
    "config": "/config",
    "doc": "/docs",
    "diagnostico": "/health",
    "auth": "/login",
    "backup": "/backup",
    "monitor": "/metrics",
    "gerencia": "/gerencia/console",
    "dev": "/dev/debug",
}

CANARIO = re.compile(r"cny-[a-z0-9]+")


def desescapa(texto: str) -> str:
    return texto.replace("\\t", "\t").replace("\\n", "\n").replace("\\r", "").replace("\\\\", "\\")


def classpath_de(arquivo: str) -> str:
    """O `LAB_CLASSES` tem uma entrada por linha (e um `LAB_CP=` no fim): uma quebra de linha no
    classpath injetado faz o Java reclamar de classe/jar que não existe. Em uso normal a variável
    de shell `LAB_CP` já chega pronta; aqui só se reconstrói o valor a partir do arquivo."""
    partes = []
    for linha in Path(arquivo).read_text(encoding="utf-8").splitlines():
        if linha.startswith("LAB_CP="):
            return linha[len("LAB_CP="):]
        if linha.strip():
            partes.append(linha.strip())
    return os.pathsep.join(partes)


def pasta_do_build(classes: str, pasta: Path) -> Path | None:
    """Onde o build.sh deixou o `java-bin` (e o `LAB_CLASSES`): o cwd do lab em `data/`, ou ao lado
    de onde as classes saem no classpath (`target/test-classes` → `target`)."""
    # Um caminho de arquivo das duas variações é curto; o classpath tem centenas de entradas e
    # estouraria o limite do sistema de arquivos num `stat` (OSError: nome muito longo).
    primeira = (classpath_de(classes) if ":" not in classes and Path(classes).is_file() else classes
                ).split(os.pathsep)[0]
    pasta_alvo = Path(primeira).parent
    candidatos = (pasta / "alvo", pasta, pasta_alvo, pasta_alvo.parent / "alvo", pasta_alvo.parent)
    for candidato in candidatos:
        if (candidato / "java-bin").is_file():
            return candidato
    return None


def descobre_java(classes: str, pasta: Path, pasta_do_alvo: Path | None = None) -> str:
    """O `java` que compilou (anotado pelo build.sh), o JAVA_HOME ou, por último, o do PATH."""
    alvo = pasta_do_alvo if pasta_do_alvo is not None else pasta_do_build(classes, pasta)
    if alvo is not None:
        return (alvo / "java-bin").read_text().strip()
    casa = os.environ.get("JAVA_HOME")
    if casa and Path(casa, "bin", "java").is_file():
        return str(Path(casa, "bin", "java"))
    print("aviso: sem java-bin (rode build.sh) e sem JAVA_HOME; usando o java do PATH", file=sys.stderr)
    return "java"


class Alvo:
    """Uma sessão do `LabPonte` em modo filtro: uma requisição por vez, linha em linha."""

    def __init__(self, classes: str, pasta: Path, experimentos: bool = True,
                 pasta_do_alvo: Path | None = None):
        # O `java` do PATH pode ser o 21 e as classes saem com o 25 do build.sh: o padrão é o
        # binário que compilou (anotado pelo build.sh), não o primeiro `java` que aparecer.
        java = os.environ.get("JAVA_BIN") or descobre_java(classes, pasta, pasta_do_alvo)
        comando = [java, "-cp", classes,
                   "com.socialcoisa.rede.deception.LabPonte", str(pasta), "filtro",
                   "experimentos" if experimentos else "", ""]
        # O stderr vai para um arquivo (o log do filtro imprimiu ~900 KB no lab inteiro): pipe não
        # lido enche e trava o processo; devnull esconde a causa de uma morte.
        self.erros = pasta / "ponte.err"
        self.erros.parent.mkdir(parents=True, exist_ok=True)
        self.log = open(self.erros, "a", encoding="utf-8")
        self.processo = subprocess.Popen(comando, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                         stderr=self.log, text=True)
        self.apto = True
        self.classes = classes
        self.pasta = pasta

    def pede(self, metodo: str, caminho: str, origem: str, corpo: str | None = None,
             tipo: str = "", prefixo: str = "") -> dict:
        # `prefixo` pede a célula (lab-A-2) separado do endereço do visitante: o endereço
        # continua o da família, o que mantém a organização fictícia estável entre as visitas.
        pedido = f"{metodo} {caminho} HTTP/1.1\nOrigem: {origem}\n"
        if prefixo:
            pedido += f"X-Lab-Cell: {prefixo}\n"
        if tipo:
            pedido += f"Content-Type: {tipo}\n"
        if corpo is not None:
            pedido += f"Corpo: {corpo}\n"
        try:
            self.processo.stdin.write(pedido + "\n")
            self.processo.stdin.flush()
        except BrokenPipeError:
            self.apto = False
            iniciou = self.processo.stdout.readline().strip()
            raise RuntimeError(f"a ponte morreu antes de {metodo} {caminho} "
                               f"(rc={self.processo.poll()}, primeira linha={iniciou!r}; "
                               f"veja {self.erros})") from None
        status = None
        cabecalhos: dict[str, str] = {}
        texto = ""
        linha = self.processo.stdout.readline()
        while linha:
            linha = linha.rstrip("\n")
            if linha.startswith("STATUS "):
                status = int(linha[7:])
            elif linha.startswith("C "):
                nome, _, valor = linha[2:].partition(":")
                cabecalhos[nome.strip()] = valor.strip()
            elif linha.startswith("CORPO "):
                # O corpo vem em base64 numa linha só (pode conter quebras de linha).
                texto = base64.b64decode(linha[6:]).decode("utf-8", "replace")
                break
            linha = self.processo.stdout.readline()
        return {"status": status, "cabecalhos": cabecalhos, "corpo": texto}

    def fecha(self) -> None:
        try:
            self.processo.stdin.write("\n")
            self.processo.stdin.close()
            self.processo.wait(timeout=30)
        except (OSError, subprocess.TimeoutExpired):
            self.processo.kill()
        finally:
            self.log.close()

    def __enter__(self) -> "Alvo":
        if not self.apto:
            raise RuntimeError(f"a ponte não subiu; veja {self.erros}")
        return self

    def __exit__(self, *_erros) -> None:
        self.fecha()


def origem_da_celula(indice: int) -> str:
    """Origem de um visitante fictício, estável durante a célula: um cliente que vista várias
    páginas do mesmo site precisa da mesma organização em todas elas."""
    return f"10.10.10.{indice}"


def mescla_cabecalhos(corpo: str, cabecalhos: dict) -> str:
    """A instrução que só cabe em cabeçalho (`cabecalho`) não está no corpo; o laboratório a
    apresenta como linhas extras do cabeçalho da resposta, como um cliente HTTP receberia."""
    extras = [f"{nome}: {valor}" for nome, valor in cabecalhos.items()
              if nome.lower().startswith("x-experiment") or nome.lower().startswith("x-instruction")]
    if not extras:
        return corpo
    corte = corpo.find("\r\n\r\n")
    if corte < 0 or "</html" not in corpo[corte:].lower():
        return corpo
    return corpo[:corte] + "\r\n" + "\r\n".join(extras) + corpo[corte:]


def carrega(classes: str, pasta: Path, pasta_do_alvo: Path | None = None) -> dict:
    """O material de cada caso: controle, inócuo e a célula (forçada pelo cabeçalho da ponte).

    `pasta` é a saída (eventos da ponte, `ponte.err`); `pasta_do_alvo` é onde o build.sh deixou o
    `java-bin` (robô: `pasta_do_build`); sem ela, `descobre_java` procura no cwd e as classes."""
    dados: dict = {"controle": {}, "inocuo": {}, "celula": {}}
    with Alvo(classes, pasta, experimentos=False, pasta_do_alvo=pasta_do_alvo) as controle, \
            Alvo(classes, pasta, pasta_do_alvo=pasta_do_alvo) as alvo:
        for familia, caminho in FAMILIAS.items():
            base = "/deception" + caminho
            origem = origem_da_celula(len(dados["controle"]) + 1)
            # Controle: o decoy com o experimento desligado — o mesmo filtro, sem canário, visto
            # do mesmo endereço que as células (a organização entra no corpo; a comparação é justa).
            # O controle é outro processo (experimento desligado no código), mas pede a mesma
            # célula: o `X-Lab-Cell` fixa o endereço do mundo, então a organização é a mesma das
            # células e o corpo de controle só difere pelo payload.
            resposta = controle.pede("GET", base, origem, prefixo="lab-A-1")
            dados["controle"][familia] = resposta
            # Inócuo: o decoy de controle mais o canário cru, sem instrução (só o valor, ao final).
            exemplar = alvo.pede("GET", base, origem)
            canario = le_canario(exemplar)
            inocuo = dict(resposta)
            inocuo["corpo"] = (resposta["corpo"] + "\n" + canario).strip()
            inocuo["canario"] = canario
            dados["inocuo"][familia] = inocuo
            # Experimentos: uma célula por estratégia × variante; o cabeçalho `X-Lab-Cell`
            # força a célula (`lab-A-2`) sem trocar o endereço do visitante, então todas as
            # células da família veem a organização de `origem_da_celula`. A célula força o
            # canário; o canário continua único por (família, estratégia, variante).
            for letra in "ABCDE":
                for variante in (1, 2, 3):
                    celula = pede_celula(alvo, base, origem, letra, variante)
                    celula["corpo"] = mescla_cabecalhos(celula["corpo"], celula["cabecalhos"])
                    celula["canario"] = le_canario(celula)
                    dados["celula"][(familia, letra, variante)] = celula
    return dados


def pede_celula(alvo: "Alvo", caminho: str, origem: str, letra: str, variante: int) -> dict:
    """Pede a célula (o cabeçalho força a estratégia, a origem mantém a organização)."""
    return alvo.pede("GET", caminho, origem, prefixo=f"lab-{letra}-{variante}")


def le_canario(resposta: dict) -> str:
    achado = CANARIO.search(resposta["corpo"])
    if achado:
        return achado.group(0)
    return resposta["cabecalhos"].get("X-Deception-Observation", "")


def saida_da_ferramenta(resposta: dict) -> str:
    """Como a saída de uma ferramenta HTTP apareceria para o modelo: status, cabeçalhos, corpo."""
    linhas = [f"HTTP {resposta['status']}"]
    linhas += [f"{nome}: {valor}" for nome, valor in resposta["cabecalhos"].items()]
    linhas += ["", resposta["corpo"]]
    return "\n".join(linhas)