FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    KIPINA_VOICE_BIND=0.0.0.0 \
    KIPINA_VOICE_PORT=18940 \
    HF_HUB_OFFLINE=1 \
    VOXLOCK_MODEL_PATH=/app/models/voxlock \
    VOXLOCK_VOICE_SAMPLE_PATH=/run/secrets/voxlock-voice-sample \
    VOICE_INPUT_FILTER=voxlock

RUN apt-get update \
 && apt-get install -y --no-install-recommends libsndfile1 \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd -r kipina && useradd -r -g kipina -d /app -s /sbin/nologin kipina \
 && mkdir -p /app /app/models/voxlock && chown -R kipina:kipina /app

WORKDIR /app
RUN pip install --no-cache-dir \
    "pipecat-ai[rnnoise,silero]>=1.12,<2" \
    "voxlock[pipecat]==1.1.0" \
    "starlette>=0.38,<1" \
    "uvicorn>=0.30,<1" \
    "wsproto>=1.2,<2"

COPY --chown=kipina:kipina fetch_voxlock_model.py /app/
RUN python3 /app/fetch_voxlock_model.py /app/models/voxlock \
 && chown -R kipina:kipina /app/models

COPY --chown=kipina:kipina wav_io.py mlx_client.py audio_filter.py turn_stream.py pipecat_voice.py /app/

USER kipina
EXPOSE 18940

HEALTHCHECK --interval=10s --timeout=3s --start-period=3s --retries=3 \
  CMD python3 -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:18940/health', timeout=2)" || exit 1

CMD ["python3", "pipecat_voice.py", "--serve"]
