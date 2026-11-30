FROM python:3.13-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt && groupadd --gid 10001 agora && useradd --uid 10001 --gid 10001 --no-create-home agora && mkdir /run/agora-agent && chown agora:agora /run/agora-agent
# Codex CLI backs the canvas agent only when AGENT_LOCAL_BACKEND=codex (demonstrations).
# Its login lives in a volume at AGENT_CODEX_HOME, separate from any operator's own Codex login.
ARG CODEX_VERSION=0.172.0
RUN apt-get update && apt-get install -y --no-install-recommends nodejs npm ca-certificates \
    && npm install -g --omit=dev "@openai/codex@${CODEX_VERSION}" && npm cache clean --force \
    && apt-get purge -y npm && apt-get autoremove -y && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /var/lib/agora-agent/codex && chown -R agora:agora /var/lib/agora-agent && chmod 700 /var/lib/agora-agent/codex
COPY LICENSE README.md ./
COPY agora_agent ./agora_agent
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 AGENT_SOCKET=/run/agora-agent/agent.sock AGENT_CODEX_HOME=/var/lib/agora-agent/codex
USER 10001:10001
CMD ["python", "-m", "agora_agent.daemon"]
