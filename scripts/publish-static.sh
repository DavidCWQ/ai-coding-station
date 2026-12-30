#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEPLOY="${ROOT}/tmp/code_deploy"
HOME_DIR="${ROOT}/homepage"

mkdir -p "${DEPLOY}" "${ROOT}/tmp/notes"

if [[ -f "${DEPLOY}/index.html" ]] && grep -q 'id="app"' "${DEPLOY}/index.html"; then
  mv -f "${DEPLOY}/index.html" "${DEPLOY}/spa.html"
fi

cp -a "${HOME_DIR}/." "${DEPLOY}/"
echo "published personal homepage into ${DEPLOY}"
