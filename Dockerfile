FROM eclipse-temurin:25-jdk-alpine@sha256:22edbb1021420ae6e248519d1af07577742314d67d4c60fcbb2e285b7e47fa78 AS builder
WORKDIR /app
RUN apk add --no-cache ca-certificates curl
ARG OPENNSFW_MODEL_COMMIT=1cbe63c555cb147fb04668e2568517c9bd2379e2
RUN mkdir -p /app/model \
    && curl --fail --location --retry 3 \
      "https://raw.githubusercontent.com/gawryco/opennsfw-onnx/${OPENNSFW_MODEL_COMMIT}/src/opennsfw_onnx/open-nsfw.onnx" \
      --output /app/model/open-nsfw.onnx \
    && echo "864bb37bf8863564b87eb330ab8c785a79a773f4e7c43cb96db52ed8611305fa  /app/model/open-nsfw.onnx" | sha256sum --check --status
COPY pom.xml mvnw ./
COPY .mvn .mvn
RUN ./mvnw dependency:go-offline -q || true
COPY src src
RUN ./mvnw package -DskipTests -q

FROM eclipse-temurin:25-jre-noble@sha256:f3dd0838e69b881cc382237d5901e74ae3705b1056ad964b2e0e523b174fef99
WORKDIR /app
COPY --from=builder /app/target/rede-0.0.1-SNAPSHOT.jar app.jar
COPY --from=builder /app/model/open-nsfw.onnx /app/data/open-nsfw.onnx
# ffmpeg remove metadados de vídeo/áudio com `-c copy` (sem transcodificar) no proxy de mídia.
# Quem abastece o apt é o `ubuntu.sources` do `ubuntu:24.04` fixado no digest (`archive` +
# `security`, com o chaveiro que a imagem do temurin não tem); o kernel.org que este
# Dockerfile fixava caiu para a rede do build e todo PR morria no "Validar build". O
# temurin de destino não tem curl, wget nem apk utilizável (rc=127), então não há sonda de
# espelho aqui. O espelho que responde ao índice pode dar 404 no `.deb` (foi o que derrubou
# a promoção do #1271): o update vem primeiro, o `.deb` sai por `apt-get download` pelo
# espelho que respondeu, e o `install` recebe só os arquivos baixados (com `./`, que é o que
# o apt reconhece como arquivo e não como nome de pacote). O curl que a sonda anterior
# instalava não fica na imagem final.
# O Trivy barra HIGH/CRITICAL com correção antes do push: a base do temurin fica com o glibc
# da publicação da imagem (locales 2.39-0ubuntu8.7 contra o 2.39-0ubuntu8.13 exigido pela
# CVE-2026-136270), e a promoção caía aqui. Sem `--no-install-recommends` (esconderia as
# atualizações da própria base) e sem `--print-uris` (atualiza a lista de simulação antes de
# imprimi-la), o `upgrade -s` imprime os pacotes da base e da instalação anteriores; a lista
# vira a dos `.deb` do `download`, e o `install` não baixa nada que não tenha saído de lá.
COPY --from=ubuntu:24.04@sha256:b7521181b30c566b297c6b60a0a59124213353c05552c67c76285ffef2866486 /etc/apt/sources.list.d/ubuntu.sources /etc/apt/sources.list.d/ubuntu.sources
COPY --from=ubuntu:24.04@sha256:b7521181b30c566b297c6b60a0a59124213353c05552c67c76285ffef2866486 /usr/share/keyrings/ubuntu-archive-keyring.gpg /usr/share/keyrings/ubuntu-archive-keyring.gpg
RUN set -eux; \
    apt-get -o Acquire::Retries=3 update; \
    apt-get -o Acquire::Retries=3 download ffmpeg libheif1 $(apt-get -s upgrade | sed -n 's/^Inst \([a-z0-9.+-]*\) .*/\1/p'); \
    set -- ./*.deb; \
    apt-get install -y "$@"; \
    rm -f *.deb; \
    rm -rf /var/lib/apt/lists/*; \
    mkdir -p /app/data; \
    groupadd --system appgroup && useradd --system --gid appgroup --no-create-home appuser; \
    chown -R appuser:appgroup /app
# CA do gateway de chamadas. O salto até ele é entre hosts, sem rede privada, então
# é TLS — e o certificado é do nosso próprio gateway, não de uma autoridade pública.
# Vem em base64 porque o build arg não carrega PEM multilinha. Sem o argumento a
# imagem é a mesma de antes: nenhum CA extra, nenhuma mudança de confiança.
#
# Vai no `cacerts` do JDK, não no bundle do sistema: `update-ca-certificates` não
# toca no truststore do Java, e é o HttpClient do Java que fala com o gateway.
ARG EPAPO_GATEWAY_CA_B64=""
RUN if [ -n "${EPAPO_GATEWAY_CA_B64}" ]; then \
      printf '%s' "${EPAPO_GATEWAY_CA_B64}" | base64 -d > /tmp/epapo-gateway.crt \
      && keytool -importcert -noprompt -trustcacerts -alias epapo-gateway \
           -file /tmp/epapo-gateway.crt \
           -keystore "${JAVA_HOME}/lib/security/cacerts" -storepass changeit \
      && rm -f /tmp/epapo-gateway.crt; \
    fi
USER appuser
EXPOSE 8081
ENTRYPOINT ["java", "--enable-native-access=ALL-UNNAMED", "-jar", "app.jar"]
