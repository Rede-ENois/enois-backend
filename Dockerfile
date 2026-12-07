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
# O apt tenta cada espelho oficial do ubuntu.sources em ordem e só desiste quando nenhum
# responde (o do kernel.org já ficou fora do ar para a rede do build e derrubou todos os PRs
# no "Validar build"). O primeiro que responder é instalado no lugar.
RUN apk add --no-cache ca-certificates \
    && ESPELHO=$(sed -n 's|^URIs: *http://\([^/]*\)/ubuntu.*|\1|p' /etc/apt/sources.list.d/ubuntu.sources | head -n1) \
    && for host in "$ESPELHO" archive.ubuntu.com security.ubuntu.com mirrors.edge.kernel.org; do \
        [ -n "$host" ] && curl -fsS -m 5 -o /dev/null "http://$host/ubuntu/dists/noble/Release" && break; \
    done \
    && sed -i "s|http://[a-z.]*/ubuntu|http://$host/ubuntu|g" /etc/apt/sources.list.d/ubuntu.sources \
    && apt-get update \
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
