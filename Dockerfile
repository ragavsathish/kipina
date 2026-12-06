FROM node:22-slim

ARG LOYLY_CYCLE=04
ARG LOYLY_SCORE=30/30
ARG LOYLY_CANDIDATE_SHA256=13a41afa4cfa21862285232afec77f7731e33b0e0bb21686c192ab4844edf56c
ARG LOYLY_SOURCE_COMMIT=d7e65ed11d59ed74bdc24f72a6e50c058590c9f7

LABEL org.opencontainers.image.title="Kipinä" \
      org.opencontainers.image.revision="${LOYLY_SOURCE_COMMIT}" \
      io.loyly.cycle="${LOYLY_CYCLE}" \
      io.loyly.score="${LOYLY_SCORE}" \
      io.loyly.candidate-sha256="${LOYLY_CANDIDATE_SHA256}" \
      io.loyly.runtime="node22+squint-cljs+pi-durable"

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

# Bake immutable Cycle 04 evidence + raw Allure 3 probe results into /cycle/
COPY harness/cycles/04/scores.json \
     harness/cycles/04/checklist.json \
     harness/cycles/04/verdicts.json \
     harness/cycles/04/contract.json \
     harness/cycles/04/acceptance.json \
     harness/cycles/04/candidate.sha256 \
     /cycle/
COPY harness/cycles/04/probes/allure-results /cycle/allure-results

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
