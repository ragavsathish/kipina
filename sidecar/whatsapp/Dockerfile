FROM golang:1.26-alpine AS build
ENV GOTOOLCHAIN=auto
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY main.go ./
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /out/kipina-whatsapp .

FROM alpine:3.21
RUN addgroup -S kipina && adduser -S kipina -G kipina && mkdir -p /data && chown kipina:kipina /data
COPY --from=build /out/kipina-whatsapp /usr/local/bin/kipina-whatsapp
USER kipina
EXPOSE 18950
HEALTHCHECK --interval=15s --timeout=3s --start-period=5s --retries=3 \
  CMD wget -qO- http://127.0.0.1:18950/health >/dev/null || exit 1
ENTRYPOINT ["/usr/local/bin/kipina-whatsapp"]
