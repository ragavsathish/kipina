# Voice Deployment: Docker Compose + Private Apple Silicon MLX Broker

This guide documents how Kipinä's Docker Compose stack (`kipina-core` + `kipina-voice`)
connects to a separately provisioned, private native **MLX Parakeet / Kokoro speech broker**
on Apple Silicon (Issue `#2`, `@item-02-009`).

## Ownership & Security Boundaries

1. **Compose owns the application:** `docker-compose.yml` runs `kipina-core`
   (`127.0.0.1:8921:8921`) and `kipina-voice` (internal Compose network only —
   **zero host ports published**).
2. **Host provisions native MLX separately:** Apple Silicon Metal/MLX inference
   runs natively on macOS outside Docker and must bind strictly to a **private
   interface** (never `0.0.0.0` or a public NIC).
3. **No silent Whisper fallback:** `kipina-voice` enforces `parakeet` STT models
   and refuses any Whisper configuration. If the broker is unreachable or stopped,
   `POST /api/voice/transcribe` returns **`503 Service Unavailable`** explicitly.
4. **Zero audio or transcript persistence/logging:** Both `kipina-core` and
   `kipina-voice` process audio strictly in memory (`Cache-Control: no-store`),
   suppress HTTP access logs in the sidecar, and write zero audio bytes or
   transcript strings to disk or SQLite on `/api/voice/transcribe` and `/api/voice/speech`.

## Host Broker Setup (Apple Silicon)

Start your host-provisioned MLX speech broker (`parakeet-tdt-0.6b-v3` STT +
`kokoro` TTS) exposing the private OpenAI-compatible speech endpoints:
- `POST /v1/audio/transcriptions` (multipart `file` 16 kHz mono 16-bit PCM WAV → `{"text": "..."}`)
- `POST /v1/audio/speech` (JSON `{"model": "kokoro", "input": "...", "voice": "alloy", "response_format": "pcm", "speed": 1.0}` → raw 24 kHz mono 16-bit PCM or WAV)
- Protected by `Authorization: Bearer $MLX_BROKER_TOKEN` (`>= 32` random characters).

Bind the broker strictly to a private host interface reachable from Docker:
- **OrbStack / Docker Desktop on macOS:** bind the broker to `127.0.0.1:8787` and
  use the default `MLX_BROKER_URL=http://host.docker.internal:8787/v1` (OrbStack
  and Docker Desktop route `host.docker.internal` privately to macOS loopback).
- **Linux / Colima / Lima VM:** bind the broker to the VM host-bridge IP or a
  private loopback forward (never `0.0.0.0`) and set `MLX_BROKER_URL` accordingly.
  `kipina-voice` rejects any non-private broker hostname/IP at request time.

## Start Kipinä via Docker Compose

Create a local `.env` (never committed):

```sh
KIPINA_TOKENS=owner=replace-with-strong-owner-token
KIPINA_VOICE_SIDECAR_TOKEN=replace-with-internal-sidecar-secret
MLX_BROKER_URL=http://host.docker.internal:8787/v1
MLX_BROKER_TOKEN=replace-with-32plus-char-broker-token
KIPINA_STT_MODEL=parakeet-tdt-0.6b-v3
KIPINA_TTS_MODEL=kokoro
```

Start the stack:

```sh
docker compose up -d --build
```

## Verification Checklist (Issue `#2`)

1. **Synthetic WAV transcription (Parakeet):**
   ```sh
   curl -fsS -X POST http://127.0.0.1:8921/api/voice/transcribe \
     -H "Authorization: Bearer $OWNER_TOKEN" \
     -H "Content-Type: audio/wav" \
     --data-binary @synthetic-16k-mono.wav
   # Expect 200: {"text":"...","provider":"parakeet","model":"parakeet-tdt-0.6b-v3"}
   ```
2. **Unauthorized calls denied (`401`):**
   ```sh
   curl -s -o /dev/null -w "%{http_code}\n" -X POST http://127.0.0.1:8921/api/voice/transcribe \
     -H "Content-Type: audio/wav" --data-binary @synthetic-16k-mono.wav
   # Expect: 401
   ```
3. **Stopped broker yields explicit `503` without fallback:**
   Stop the host MLX broker and re-run step 1; expect `503` with
   `"Parakeet transcription broker is unavailable; no fallback is configured."`
4. **Speech output preserved (Kokoro):**
   Restart the broker and run:
   ```sh
   curl -fsS -X POST http://127.0.0.1:8921/api/voice/speech \
     -H "Authorization: Bearer $OWNER_TOKEN" \
     -H "Content-Type: application/json" \
     -d '{"input":"Kipina voice check"}' -o /tmp/speech.wav && file /tmp/speech.wav
   # Expect: RIFF (little-endian) data, WAVE audio, Microsoft PCM, 16 bit, mono 24000 Hz
   ```
5. **No public exposure & no audio/transcript logging or persistence:**
   - `docker compose ps` shows only `127.0.0.1:8921->8921/tcp` on `kipina-core` and no published port on `kipina-voice`.
   - `docker compose logs kipina-core kipina-voice` contains neither submitted audio nor returned transcripts.
   - `/data/kipina.sqlite` contains zero rows storing the transcribed text from `/api/voice/transcribe`.
