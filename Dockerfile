FROM babashka/babashka:1.13.230-alpine

RUN apk add --no-cache sqlite bash \
 && addgroup -S kipina && adduser -S -G kipina kipina

WORKDIR /app
COPY docs/plan/tokens.json /app/docs/plan/tokens.json
COPY impl /app/impl

RUN mkdir -p /data && chown -R kipina:kipina /app /data

USER kipina
ENV KIPINA_HOST=0.0.0.0 \
    PORT=8921 \
    KIPINA_DB_PATH=/data/kipina.sqlite \
    KIPINA_TOKENS_PATH=/app/docs/plan/tokens.json \
    KIPINA_WORKSPACES=main,docs

EXPOSE 8921
HEALTHCHECK --interval=10s --timeout=3s --start-period=5s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8921/health || exit 1

WORKDIR /app/impl
CMD ["bb", "-m", "kipina.server", "8921"]
