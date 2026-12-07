FROM node:22-slim@sha256:be979e5523c76fa4d5ca4ebd3099078f220aa47ec39c48ad5b5df9314debd6eb

ARG LOYLY_CYCLE=05
ARG LOYLY_SLICE=all-01-05-c3-context4
ARG LOYLY_SCORE=31/31
ARG LOYLY_PANEL_OUTCOME=skipped
ARG LOYLY_CANDIDATE_SHA256=3793195b344438837d338d15d8f0f6354d0688efc97e93dfbfa5b1a428b48237
ARG LOYLY_CHECKLIST_SHA256=199bbd67ffff11c3666d70e51b3b862d0f8a8b17eaa0bf3dbb3786ba241919fa
ARG LOYLY_SCORES_SHA256=ff1e26ecc2aca0b5ad706511a43e31474121f2d6f1921f5321fab9f025e1ab34
ARG LOYLY_SOURCE_COMMIT=d16e245c9c9cc7afccae1c53e7e3d12cb639b913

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
 && groupadd -r kipina && useradd -r -g kipina -d /app -s /sbin/nologin kipina

WORKDIR /app/impl
COPY impl/package.json impl/package-lock.json impl/squint.edn /app/impl/
RUN npm ci --no-audit --no-fund

COPY impl/cljs /app/impl/cljs
COPY impl/resources /app/impl/resources
COPY docs/plan/tokens.json /app/docs/plan/tokens.json
RUN npm run build

# Bake immutable Cycle 05 evidence + raw Allure 3 probe results into /cycle/
COPY harness/cycles/05/scores.json \
     harness/cycles/05/checklist.json \
     harness/cycles/05/verdicts.json \
     harness/cycles/05/contract.json \
     harness/cycles/05/acceptance.json \
     harness/cycles/05/candidate.sha256 \
     /cycle/
COPY harness/cycles/05/probes/allure-results /cycle/allure-results

RUN mkdir -p /data /tmp && chown -R kipina:kipina /app /data /cycle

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
