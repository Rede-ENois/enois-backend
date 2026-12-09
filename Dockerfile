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
# O apt lê o ubuntu.sources que veio no `ubuntu:24.04` oficial (resolvido por digest): o
# espelho do kernel.org que este Dockerfile fixava caiu para a rede do build e todo PR morria
# no "Validar build". O `ubuntu.sources` não fica na camada da imagem.
COPY --from=ubuntu:24.04@sha256:b7521181b30c566b297c6b60a0a59124213353c05552c67c76285ffef2866486 /etc/apt/sources.list.d/ubuntu.sources /etc/apt/sources.list.d/ubuntu.sources
# Um dos dois espelhos oficiais (archive/security) respondeu ao índice e deu 404 no `.deb` do
# libheif, e o build da imagem de prod caiu no "Build & Push → Harbor" da promoção com o
# "Validar build" do PR verde: cada rede escolhe. Então os dois entram, qualquer um serve
# (`nofail`), e o `curl` confere que as duas portas do espelho respondem antes do apt — um
# espelho pela metade é descartado em vez de gastar a janela do passo.
# A imagem jre-noble não traz `curl`; ele vem do apt do espelho original antes da escolha.
RUN set -eux; \
    . /etc/os-release; \
    if ! command -v curl >/dev/null; then \
      apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*; \
    fi; \
    for host in archive.ubuntu.com security.ubuntu.com; do \
      if curl -fsS --retry 2 --max-time 20 -o /dev/null "http://${host}/ubuntu/dists/${VERSION_CODENAME}/Release"; then \
        mirror="http://${host}/ubuntu"; break; \
      fi; \
    done; \
    [ -n "${mirror:-}" ] || { echo "nenhum espelho oficial respondeu" >&2; exit 1; }; \
    sed -i -E "s|^URIs:.*|URIs: ${mirror}|" /etc/apt/sources.list.d/ubuntu.sources; \
    grep -q "^URIs: ${mirror}\$" /etc/apt/sources.list.d/ubuntu.sources
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg libheif1 \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /app/data \
    && groupadd --system appgroup && useradd --system --gid appgroup --no-create-home appuser \
    && chown -R appuser:appgroup /app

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
