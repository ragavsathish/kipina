FROM node:22-slim@sha256:be979e5523c76fa4d5ca4ebd3099078f220aa47ec39c48ad5b5df9314debd6eb

ARG LOYLY_CYCLE=07
ARG LOYLY_SLICE=all-01-05-c3-mattermost-bridge
ARG LOYLY_SCORE=33/33
ARG LOYLY_PANEL_OUTCOME=skipped
ARG LOYLY_CANDIDATE_SHA256=8360f6fbead2910e5bd0e7790cd4023db3de23652fe2986305fedca7217eb370
ARG LOYLY_CHECKLIST_SHA256=
ARG LOYLY_SCORES_SHA256=
ARG LOYLY_SOURCE_COMMIT=acaa09b30e389bb06296ecca6779097adab0e59d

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

# Bake immutable Cycle 07 evidence into /cycle/
COPY --chown=kipina:kipina harness/cycles/07/scores.json \
     harness/cycles/07/checklist.json \
     harness/cycles/07/verdicts.json \
     harness/cycles/07/contract.json \
     harness/cycles/07/candidate.sha256 \
     /cycle/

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
