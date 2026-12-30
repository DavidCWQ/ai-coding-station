#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="${PROJECT_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
BRANCH="${DEPLOY_BRANCH:-main}"
COMPOSE_FILE="${COMPOSE_FILE:-compose.prod.yaml}"

echo "[deploy] project dir: ${PROJECT_DIR}"
echo "[deploy] branch: ${BRANCH}"
echo "[deploy] compose file: ${COMPOSE_FILE}"

cd "${PROJECT_DIR}"

# 旧的 CD 会在拉取前 chmod +x。只改了执行权限时，git pull 会拒绝覆盖这个文件。
if ! git diff --quiet -- scripts/deploy-prod.sh && [[ -z "$(git diff --numstat -- scripts/deploy-prod.sh)" ]]; then
  echo "[deploy] clearing executable-bit drift on scripts/deploy-prod.sh"
  git checkout -- scripts/deploy-prod.sh
fi

echo "[deploy] syncing latest code..."
git fetch origin "${BRANCH}"
git checkout "${BRANCH}"
git pull --ff-only origin "${BRANCH}"

echo "[deploy] ensuring temp directories..."
mkdir -p tmp/code_output tmp/code_deploy tmp/covers tmp/avatars tmp/site_data/versions tmp/site_worker certbot/www certbot/conf /root/blog-notes /root/resume
# site-worker 以 uid 1000 写任务目录。
chown -R 1000:1000 tmp/site_worker
chmod 755 tmp/site_worker

# 未写进 .env 时也拉起站点浏览器。SITE_ROLLOUT 仍由 .env 决定，空值不会切换现有应用。
export COMPOSE_PROFILES="${COMPOSE_PROFILES:-site}"

echo "[deploy] ensuring TLS files exist so nginx can start..."
bash "${PROJECT_DIR}/scripts/ssl-certbot.sh" ensure-placeholder

echo "[deploy] pulling latest base images..."
docker compose -f "${COMPOSE_FILE}" pull

echo "[deploy] rebuilding and restarting services..."
docker compose -f "${COMPOSE_FILE}" up -d --build --remove-orphans

# 前端容器会先写入 Vue，再覆盖个人主页。这里再叠一次，避免旧命令把 Vue 的 index.html 留在根路径。
echo "[deploy] publishing personal homepage over the Vue build..."
bash "${PROJECT_DIR}/scripts/publish-static.sh"

echo "[deploy] issuing or renewing Let's Encrypt certificates..."
if ! bash "${PROJECT_DIR}/scripts/ssl-certbot.sh" issue-or-renew; then
  echo "[deploy] TLS issue/renew failed; nginx will keep the previous or placeholder cert"
fi

# git pull 会换掉单文件挂载的 inode。只 reload 时，容器仍读着旧的 nginx 配置。
echo "[deploy] recreating nginx so the replaced config file is mounted..."
docker compose -f "${COMPOSE_FILE}" up -d --force-recreate --no-deps nginx

echo "[deploy] reloading nginx to pick up certificates..."
if ! bash "${PROJECT_DIR}/scripts/ssl-certbot.sh" reload; then
  echo "[deploy] nginx reload skipped"
fi

echo "[deploy] removing dangling images..."
docker image prune -f

echo "[deploy] done."
