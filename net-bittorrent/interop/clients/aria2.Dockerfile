# aria2 : paquet de Debian testing.
FROM debian:testing-slim
RUN apt-get update && apt-get install -y --no-install-recommends aria2 ca-certificates && rm -rf /var/lib/apt/lists/*
