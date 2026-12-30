FROM loyly-builder-clj:latest

ARG LOYLY_CYCLE=latest
ARG LOYLY_SLICE=01-05-whole-product
ARG LOYLY_SCORE=
ARG LOYLY_CANDIDATE_SHA256=
ARG LOYLY_SOURCE_COMMIT=

LABEL org.opencontainers.image.title="Kipinä (${LOYLY_SLICE})" \
      org.opencontainers.image.source="https://github.com/ragavsathish/kipina" \
      org.opencontainers.image.revision="${LOYLY_SOURCE_COMMIT}" \
      io.loyly.cycle="${LOYLY_CYCLE}" \
      io.loyly.slice="${LOYLY_SLICE}" \
      io.loyly.score="${LOYLY_SCORE}" \
      io.loyly.candidate-sha256="${LOYLY_CANDIDATE_SHA256}" \
      io.loyly.runtime="jvm-clojure-1.12+http-kit+reitit-ring+next.jdbc+sqlite-jdbc"

RUN groupadd -r kipina && useradd -r -g kipina -d /app -s /sbin/nologin kipina \
 && mkdir -p /app/impl /app/docs/plan /data /tmp \
 && chown -R kipina:kipina /app /data

WORKDIR /app/impl
COPY --chown=kipina:kipina impl/deps.edn impl/start.sh impl/test.sh /app/impl/
COPY --chown=kipina:kipina impl/src /app/impl/src
COPY --chown=kipina:kipina impl/resources /app/impl/resources
COPY --chown=kipina:kipina impl/test /app/impl/test
COPY --chown=kipina:kipina docs/plan/tokens.json /app/docs/plan/tokens.json

# Pre-compute immutable JVM Clojure classpath so --read-only containers never write .cpcache
RUN clojure -Spath > /app/impl/classpath.txt \
 && rm -rf /app/impl/.cpcache \
 && chown kipina:kipina /app/impl/classpath.txt

USER kipina
ENV PORT=8921 \
    KIPINA_HOST=0.0.0.0 \
    KIPINA_DB_PATH=/data/kipina.sqlite \
    KIPINA_DESIGN_TOKENS_PATH=/app/docs/plan/tokens.json

EXPOSE 8921
HEALTHCHECK --interval=10s --timeout=3s --start-period=5s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8921/health || exit 1

WORKDIR /app/impl
CMD ["sh", "-c", "exec java -cp \"$(cat /app/impl/classpath.txt)\" clojure.main -m kipina.core \"${PORT:-8921}\""]
