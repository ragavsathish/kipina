FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    KIPINA_VOICE_BIND=0.0.0.0 \
    KIPINA_VOICE_PORT=18940

RUN groupadd -r kipina && useradd -r -g kipina -d /app -s /sbin/nologin kipina \
 && mkdir -p /app && chown -R kipina:kipina /app

WORKDIR /app
COPY --chown=kipina:kipina wav_io.py mlx_client.py pipecat_voice.py /app/

USER kipina
EXPOSE 18940

HEALTHCHECK --interval=10s --timeout=3s --start-period=3s --retries=3 \
  CMD python3 -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:18940/health', timeout=2)" || exit 1

CMD ["python3", "pipecat_voice.py", "--serve"]
