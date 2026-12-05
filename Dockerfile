FROM clojure:temurin-21-tools-deps-bookworm-slim

ARG LOYLY_CYCLE=03
ARG LOYLY_SCORE=23/23
ARG LOYLY_CANDIDATE_SHA256=d223176a26caca259ba5407303ee58f3080d5a37fd4ac2cd6717c2bcf39481ca
ARG LOYLY_SOURCE_COMMIT=d167c94edb0ae2f2c1935f488117b77e15989800

LABEL org.opencontainers.image.title="Kipinä" \
      org.opencontainers.image.revision="${LOYLY_SOURCE_COMMIT}" \
      io.loyly.cycle="${LOYLY_CYCLE}" \
      io.loyly.score="${LOYLY_SCORE}" \
      io.loyly.candidate-sha256="${LOYLY_CANDIDATE_SHA256}"

RUN apt-get update && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd -r kipina && useradd -r -g kipina -d /app -s /sbin/nologin kipina

WORKDIR /app/impl
COPY impl/deps.edn /app/impl/deps.edn
RUN clojure -Sdeps '{:mvn/local-repo "/app/.m2/repository"}' -P \
 && clojure -Sdeps '{:mvn/local-repo "/app/.m2/repository"}' -Spath > /app/classpath.txt

COPY impl/src /app/impl/src
COPY impl/resources /app/impl/resources
COPY docs/plan/tokens.json /app/docs/plan/tokens.json

# Bake immutable Cycle evidence + raw Allure 3 probe results into /cycle/
COPY harness/cycles/03/scores.json \
     harness/cycles/03/checklist.json \
     harness/cycles/03/verdicts.json \
     harness/cycles/03/contract.json \
     harness/cycles/03/acceptance.json \
     harness/cycles/03/candidate.sha256 \
     /cycle/
COPY harness/cycles/03/probes/allure-results /cycle/allure-results

RUN mkdir -p /data /tmp /app/native \
 && (cd /tmp && jar xf /app/.m2/repository/org/xerial/sqlite-jdbc/3.46.1.3/sqlite-jdbc-3.46.1.3.jar org/sqlite/native/Linux/x86_64/libsqlitejdbc.so \
     && mv /tmp/org/sqlite/native/Linux/x86_64/libsqlitejdbc.so /app/native/libsqlitejdbc.so \
     && rm -rf /tmp/org) \
 && chown -R kipina:kipina /app /data /cycle

USER kipina
ENV PORT=8921 \
    KIPINA_DB_PATH=/data/kipina.sqlite \
    KIPINA_TOKENS_PATH=/app/docs/plan/tokens.json

EXPOSE 8921
HEALTHCHECK --interval=10s --timeout=3s --start-period=10s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8921/health || exit 1

WORKDIR /app/impl
CMD ["sh", "-c", "exec java -Djava.io.tmpdir=/tmp -Dorg.sqlite.lib.path=/app/native -Dorg.sqlite.lib.name=libsqlitejdbc.so -cp \"$(cat /app/classpath.txt)\" clojure.main -m kipina.main"]
