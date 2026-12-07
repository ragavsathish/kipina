FROM node:22-slim@sha256:be979e5523c76fa4d5ca4ebd3099078f220aa47ec39c48ad5b5df9314debd6eb

ARG LOYLY_CYCLE=06
ARG LOYLY_SLICE=all-01-05-c3-context5
ARG LOYLY_SCORE=32/32
ARG LOYLY_PANEL_OUTCOME=skipped
ARG LOYLY_CANDIDATE_SHA256=d64d45917cd9779a1f70b46038da4293c8df243c6b296b578c76824b2aa2d3b9
ARG LOYLY_CHECKLIST_SHA256=2419eb96b6c72cbbae693656df147cb3cdc20ef3dbc245a3641bf9bfeb4ff35e
ARG LOYLY_SCORES_SHA256=fd9ac9c183021d0faa83b030e9971bbb68259406109bd62d209d1ad00a87c44e
ARG LOYLY_SOURCE_COMMIT=fc60c95ed2d78fbe53bb3e4533049ae0b195af5f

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
      io.loyly.runtime="node22+squint-cljs+pi-durable+pi-ai+acp"

RUN apt-get update && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd -r kipina && useradd -r -g kipina -d /app -s /sbin/nologin kipina \
 && mkdir -p /app/impl /app/bin /data /tmp /cycle \
 && chown -R kipina:kipina /app /data /cycle

WORKDIR /app/impl
COPY --chown=kipina:kipina impl/package.json impl/package-lock.json impl/squint.edn /app/impl/
RUN npm ci --no-audit --no-fund

COPY --chown=kipina:kipina impl/cljs /app/impl/cljs
COPY --chown=kipina:kipina impl/resources /app/impl/resources
COPY --chown=kipina:kipina bin/kipina-pull-raw /app/bin/kipina-pull-raw
COPY --chown=kipina:kipina docs/plan/tokens.json /app/docs/plan/tokens.json
RUN npm run build

# Bake immutable Cycle 06 evidence + raw Allure 3 probe results into /cycle/
COPY --chown=kipina:kipina harness/cycles/06/scores.json \
     harness/cycles/06/checklist.json \
     harness/cycles/06/verdicts.json \
     harness/cycles/06/contract.json \
     harness/cycles/06/acceptance.json \
     harness/cycles/06/candidate.sha256 \
     /cycle/
COPY --chown=kipina:kipina harness/cycles/06/probes/allure-results /cycle/allure-results

USER kipina
ENV PORT=8921 \
    KIPINA_HOST=0.0.0.0 \
    KIPINA_DB_PATH=/data/kipina.sqlite \
    KIPINA_TOKENS_PATH=/app/docs/plan/tokens.json

EXPOSE 8921
HEALTHCHECK --interval=10s --timeout=3s --start-period=5s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8921/health || exit 1

WORKDIR /app/impl
CMD ["node", "dist/kipina/main.mjs"]
