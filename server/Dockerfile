# OpenTV recorder - Render free web service (512 MB RAM, ephemeral disk).
# Build context is ./server (see render.yaml: dockerContext).
FROM python:3.12-slim

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1

RUN apt-get update \
 && apt-get install -y --no-install-recommends ffmpeg ca-certificates \
 && rm -rf /var/lib/apt/lists/*

# Run as an unprivileged user; recordings live in /tmp (ephemeral on Render).
RUN useradd --system --create-home --uid 10001 recorder \
 && mkdir -p /tmp/opentv-recordings \
 && chown recorder /tmp/opentv-recordings

WORKDIR /app
COPY server.py ./
USER recorder

# Render injects PORT (10000 by default); server.py reads $PORT and binds 0.0.0.0.
EXPOSE 10000
CMD ["python", "server.py"]
