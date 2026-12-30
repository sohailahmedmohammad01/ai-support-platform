#!/bin/bash
# Start the whole platform: ./run.sh   Stop it with Ctrl+C.
# Other uses: ./run.sh setup | test | smoke | page | reset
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

# Node.js builds the web page. It stays in this folder too.
if [ ! -x .tools/node/bin/node ]; then
  case "$(uname -sm)" in
    "Darwin arm64")  node=darwin-arm64 sum=3c50870c74752340f1413be9b5005f1b1d71dbbe8e1a890a9425568614a75b5b ;;
    "Darwin x86_64") node=darwin-x64   sum=c31d8e8e0312aa534472f9bbc08745cc00df11ec32038a29a52c34a486478741 ;;
    "Linux aarch64") node=linux-arm64  sum=c43161714546e5d65752727747aa2cec49248b03429bc26d406a8c1b097cee85 ;;
    "Linux x86_64")  node=linux-x64    sum=041b90ba23e6cdf953295aa9eb437e4eba1e161eb492d52b63c1860ae428a463 ;;
    *) echo "No Node.js build for $(uname -sm)."; exit 1 ;;
  esac
  echo "Downloading Node.js (about 50 MB)..."
  curl -fsSL -o .tools/node.tgz "https://nodejs.org/dist/v22.24.0/node-v22.24.0-$node.tar.gz"
  [ "$(openssl dgst -sha256 -r .tools/node.tgz | cut -d' ' -f1)" = "$sum" ] || { echo "The Node.js download is damaged."; exit 1; }
  mkdir -p .tools/node && tar -xzf .tools/node.tgz -C .tools/node --strip-components 1 && rm .tools/node.tgz
fi
export PATH="$PWD/.tools/node/bin:$PATH"
# npm writes its own copy of the lock file, so an older copy means that something changed.
[ web/node_modules/.package-lock.json -nt web/package-lock.json ] || (cd web && npm ci --ignore-scripts --no-audit --no-fund --silent)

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
    (cd web && npm run --silent build -- --logLevel warn && npm test --silent)
    docker compose up --detach --wait --quiet-pull postgres
    sh ./mvnw -q -B verify
    (cd assistant && .venv/bin/python -m unittest)
    echo "All tests passed." ;;
  # While the platform runs: the page on port 5173, which shows changes to web/ at once.
  page) cd web && exec npm run dev ;;
  smoke) (cd assistant && .venv/bin/python tests/smoke.py) ;;
  start)
    trap 'kill $(jobs -p) 2>/dev/null || true' EXIT
    docker compose up --detach --wait --quiet-pull
    start_model
    (cd web && npm run --silent build -- --logLevel warn)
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
  *) echo "Use: ./run.sh [setup|test|smoke|page|reset]"; exit 2 ;;
esac
