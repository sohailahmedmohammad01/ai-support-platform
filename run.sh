#!/bin/bash
# Start the whole platform: ./run.sh   Stop it with Ctrl+C.
# Other uses: ./run.sh setup | test | smoke | reset
set -euo pipefail
cd "$(dirname "$0")"
export PATH="$PATH:$HOME/.docker/bin"

export UV_PYTHON_INSTALL_DIR="$PWD/.tools/python" MODEL_CACHE="$PWD/.tools/search-models"
export LOCAL_MODEL="${LOCAL_MODEL:-qwen3:8b}"
if [ ! -x .tools/uv/bin/uv ]; then
  python3 -m venv .tools/uv
  .tools/uv/bin/pip install --quiet --disable-pip-version-check uv==0.14.0
fi
(cd assistant && ../.tools/uv/bin/uv sync --quiet --locked)

if [ ! -f .env ]; then
  (umask 077; for name in JWT_SECRET GATEWAY_SECRET DB_PASSWORD; do echo "$name=$(openssl rand -hex 32)"; done > .env
   echo "DEMO_PASSWORD=demo-$(openssl rand -hex 6)" >> .env)
  echo "Created .env with random secrets and a demo password."
fi
set -a; . ./.env; set +a
# Not 5432, because many computers already run a PostgreSQL there.
export DB_PORT="${DB_PORT:-5440}" QDRANT_URL="${QDRANT_URL-http://127.0.0.1:6333}"
export DB_URL="jdbc:postgresql://127.0.0.1:$DB_PORT/platform"
export CHATS_DB="postgresql://platform:$DB_PASSWORD@127.0.0.1:$DB_PORT/platform"
# Docker Desktop on a Mac doesn't always create the usual address that the Java tests look for.
[ -S /var/run/docker.sock ] || export DOCKER_HOST="unix://$HOME/.docker/run/docker.sock"

# Uses an Ollama that already runs, else one that is installed, else downloads it here (macOS only).
start_model() {
  if ! curl -sf http://127.0.0.1:11434/api/version >/dev/null; then
    local ollama; ollama=$(command -v ollama || echo .tools/ollama/ollama)
    if [ ! -x "$ollama" ]; then
      [ "$(uname)" = Darwin ] || { echo "Install Ollama from https://ollama.com, then run this again."; exit 1; }
      echo "Downloading Ollama (195 MB)..."
      mkdir -p .tools/ollama
      curl -fL --progress-bar -o .tools/ollama.tgz \
        https://github.com/ollama/ollama/releases/download/v0.40.25/ollama-darwin.tgz
      echo "156f23311c9c6fe4c103f9f8dcbb9333856993d670991ab77205cfe23eadd988  .tools/ollama.tgz" | shasum -a 256 -c - >/dev/null
      tar -xzf .tools/ollama.tgz -C .tools/ollama && rm .tools/ollama.tgz
    fi
    # Room for the instructions, the orders and a whole chat. More would need more memory.
    OLLAMA_CONTEXT_LENGTH=8192 OLLAMA_KEEP_ALIVE=30m OLLAMA_MODELS="$PWD/.tools/models" \
      "$ollama" serve > .tools/ollama.log 2>&1 &
    until curl -sf http://127.0.0.1:11434/api/version >/dev/null; do sleep 1; done
  fi
  if ! curl -sf http://127.0.0.1:11434/api/show -d "{\"model\": \"$LOCAL_MODEL\"}" >/dev/null; then
    echo "Downloading the model $LOCAL_MODEL (5.2 GB for the default one). This happens once."
    curl -sf http://127.0.0.1:11434/api/pull -d "{\"model\": \"$LOCAL_MODEL\", \"stream\": false}" >/dev/null
  fi
}

case "${1:-start}" in
  setup) exit ;;
  reset) docker compose down --volumes; echo "Demo data cleared." ;;
  test)
    docker compose up --detach --wait --quiet-pull postgres
    sh ./mvnw -q -B verify
    (cd assistant && .venv/bin/python -m unittest)
    echo "All tests passed." ;;
  smoke) (cd assistant && .venv/bin/python tests/smoke.py) ;;
  start)
    trap 'kill $(jobs -p) 2>/dev/null || true' EXIT
    docker compose up --detach --wait --quiet-pull
    start_model
    sh ./mvnw -q -B -DskipTests package
    # The simulated backup gives the same sentence to everybody, so real chats don't use it.
    GATEWAY_ROUTES_SUPPORT="${GATEWAY_ROUTES_SUPPORT:-local}" java -jar gateway/target/gateway.jar &
    java -jar orders/target/orders.jar &
    java -Xmx256m -jar audit/target/audit.jar &
    (cd assistant && exec .venv/bin/uvicorn assistant.api:app --host 127.0.0.1 --port 8000) &
    services=$(jobs -pr | wc -l)
    until curl -sf http://127.0.0.1:8101/actuator/health >/dev/null \
        && curl -sf http://127.0.0.1:8102/actuator/health >/dev/null \
        && curl -sf http://127.0.0.1:8000/health >/dev/null && curl -sf http://127.0.0.1:8080/ >/dev/null; do
      [ "$(jobs -pr | wc -l)" -eq "$services" ] || { echo "A service stopped. See the messages above."; exit 1; }
      sleep 1
    done
    echo; echo "Ready: http://localhost:8080   The password is DEMO_PASSWORD in .env"
    wait ;;
  *) echo "Use: ./run.sh [setup|test|smoke|reset]"; exit 2 ;;
esac
