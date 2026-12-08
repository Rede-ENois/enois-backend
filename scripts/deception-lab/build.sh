#!/usr/bin/env bash
# Prepara o laboratório: compila o backend (o alvo) e o LabPonte (a ponte de teste) e grava o
# classpath numa linha. Nada de rede além do Maven offline.
set -euo pipefail
raiz="$(cd "$(dirname "$0")/../.." && pwd)"
pasta="${LAB_PASTA:-$raiz/data/deception/experimentos/alvo}"
mkdir -p "$pasta"
cd "$raiz"
echo "compilando o backend e o LabPonte…"
./mvnw -o -q -B test-compile -DskipTests -Dtest=LabPonte -Dsurefire.failIfNoSpecifiedTests=false
if [ ! -f "$pasta/classpath-runtime.txt" ]; then
  ./mvnw -o -q -B dependency:build-classpath -Dmdep.outputFile="$pasta/classpath-runtime.txt" \
    -Dmdep.includeScope=runtime
fi
# Uma entrada por linha (o lab une com `:`): `source LAB_CLASSES` dá o `LAB_CP`, e uma quebra de
# linha no arquivo vira um javac "classe não encontrada" silencioso; por linha, o erro aparece.
tr ':' '\n' < "$pasta/classpath-runtime.txt" | sed '/^$/d' > "$pasta/LAB_CLASSES"
sed -i "1i $raiz/target/test-classes" "$pasta/LAB_CLASSES"
sed -i "1i $raiz/target/classes" "$pasta/LAB_CLASSES"
LAB_CP="$(tr '\n' ':' < "$pasta/LAB_CLASSES")"
printf '%s\n' "LAB_CP=$LAB_CP" > "$pasta/LAB_AMBIENTE"
echo "pronto: $pasta/LAB_CLASSES"
# O runtime que compilou fica anotado: o `java` do PATH pode ser outro (e as classes não abrem).
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  echo "$JAVA_HOME/bin/java" > "$pasta/java-bin"
else
  command -v java > "$pasta/java-bin"
fi
echo "runtime: $("$(cat "$pasta/java-bin")" -version 2>&1 | head -1)"
# O caminho do JDK vai junto: `export JAVA_HOME=...; export PATH=$JAVA_HOME/bin:$PATH` (e o mvnw).
echo "export JAVA_HOME=$(dirname "$(dirname "$(cat "$pasta/java-bin")")")" >> "$pasta/LAB_AMBIENTE"
