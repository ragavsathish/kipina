FROM loyly-builder-clj:latest

ARG LOYLY_CYCLE=13
ARG LOYLY_SLICE=01-owner-session-task-core-clj
ARG LOYLY_SCORE=11/12
ARG LOYLY_PANEL_OUTCOME=skipped
ARG LOYLY_CANDIDATE_SHA256=67540b0e1c5007562ab47737bee8e0df799e9db54361aad2fecfe3bc5361d809
ARG LOYLY_CHECKLIST_SHA256=
ARG LOYLY_SCORES_SHA256=
ARG LOYLY_SOURCE_COMMIT=a9002415665b724e6a255e977748c72eaded1e7c

LABEL org.opencontainers.image.title="Kipinä Cycle ${LOYLY_CYCLE} (${LOYLY_SLICE})" \
      org.opencontainers.image.source="https://github.com/ragavsathish/kipina" \
      org.opencontainers.image.revision="${LOYLY_SOURCE_COMMIT}" \
      io.loyly.cycle="${LOYLY_CYCLE}" \
      io.loyly.slice="${LOYLY_SLICE}" \
      io.loyly.score="${LOYLY_SCORE}" \
      io.loyly.panel-outcome="${LOYLY_PANEL_OUTCOME}" \
      io.loyly.candidate-sha256="${LOYLY_CANDIDATE_SHA256}" \
      io.loyly.checklist-sha256="${LOYLY_CHECKLIST_SHA256}" \
      io.loyly.scores-sha256="${LOYLY_SCORES_SHA256}" \
      io.loyly.runtime="jvm-clojure-1.12+http-kit+sqlite-jdbc+hiccup"

RUN groupadd -r kipina && useradd -r -g kipina -d /app -s /sbin/nologin kipina \
 && mkdir -p /app/impl /app/docs/plan /data /tmp /cycle \
 && chown -R kipina:kipina /app /data /cycle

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

# Bake immutable Cycle 19 evidence into /cycle/
COPY --chown=kipina:kipina harness/cycles/19/scores.json \
     harness/cycles/19/checklist.json \
     harness/cycles/19/verdicts.json \
     harness/cycles/19/contract.json \
     harness/cycles/19/acceptance.json \
     harness/cycles/19/candidate.sha256 \
     /cycle/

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
