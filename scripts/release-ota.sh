#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT_DIR}"

# Auto-adopt macOS system HTTP/HTTPS proxy (e.g. Clash/Mihomo) for gh/git when not explicitly set
if [[ -z "${HTTPS_PROXY:-}" && -z "${https_proxy:-}" ]] && command -v scutil >/dev/null 2>&1; then
  SYS_PROXY_ENABLED="$(scutil --proxy | awk '/HTTPEnable/ {print $3; exit}')"
  SYS_PROXY_HOST="$(scutil --proxy | awk '/HTTPProxy/ {print $3; exit}')"
  SYS_PROXY_PORT="$(scutil --proxy | awk '/HTTPPort/ {print $3; exit}')"
  if [[ "${SYS_PROXY_ENABLED}" == "1" && -n "${SYS_PROXY_HOST}" && -n "${SYS_PROXY_PORT}" ]]; then
    export HTTP_PROXY="http://${SYS_PROXY_HOST}:${SYS_PROXY_PORT}"
    export HTTPS_PROXY="http://${SYS_PROXY_HOST}:${SYS_PROXY_PORT}"
  fi
fi

MODE="build-only"
SKIP_BUILD="false"
PORT="18680"
GITHUB_REPO="${OMS_BROWSER_GITHUB_REPO:-dqrcsc/oms-browser}"
RELEASE_NOTES="支持一键设为默认浏览器、AI 语音/自然语言直搜 Google/arXiv 与应用内验签自动更新"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --skip-build)
      SKIP_BUILD="true"
      shift
      ;;
    --serve-lan)
      MODE="serve-lan"
      if [[ $# -ge 2 && "$2" =~ ^[0-9]+$ ]]; then
        PORT="$2"
        shift
      fi
      shift
      ;;
    --publish-github)
      MODE="publish-github"
      if [[ $# -ge 2 && "$2" != --* ]]; then
        GITHUB_REPO="$2"
        shift
      fi
      shift
      ;;
    --notes)
      RELEASE_NOTES="${2:-$RELEASE_NOTES}"
      shift 2
      ;;
    *)
      echo "用法: $0 [--serve-lan [port]] [--publish-github [owner/repo]] [--notes '...']"
      exit 1
      ;;
  esac
done

if [[ "${SKIP_BUILD}" != "true" ]]; then
  echo "▶ [1/3] 构建与青简同签名的 Release APK..."
  ./scripts/run-gradle.sh assembleRelease --no-daemon
else
  echo "▶ [1/3] 复用当前已构建的 Release APK (--skip-build)..."
fi

VERSION_NAME="$(sed -n 's/.*versionName = "\([^"]*\)".*/\1/p' app/build.gradle.kts | head -n 1)"
VERSION_CODE="$(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' app/build.gradle.kts | head -n 1)"
RAW_APK="app/build/outputs/apk/release/app-release.apk"

if [[ ! -f "${RAW_APK}" ]]; then
  echo "✗ 未找到构建产物 ${RAW_APK}"
  exit 1
fi

OUT_APK="OmsBrowser-v${VERSION_NAME}.apk"
OUT_ZIP="OmsBrowser-v${VERSION_NAME}.zip"
cp -f "${RAW_APK}" "${OUT_APK}"
rm -f "${OUT_ZIP}"
zip -q "${OUT_ZIP}" "${OUT_APK}"

SHA256="$(shasum -a 256 "${OUT_APK}" | awk '{print $1}')"
SIZE_BYTES="$(stat -f%z "${OUT_APK}")"

echo "▶ [2/3] 生成验签清单 ota-manifest.json..."
if [[ "${MODE}" == "publish-github" ]]; then
  DOWNLOAD_URL="https://github.com/${GITHUB_REPO}/releases/download/v${VERSION_NAME}/${OUT_APK}"
else
  DOWNLOAD_URL="/${OUT_APK}"
fi

cat > ota-manifest.json <<EOF
{
  "versionName": "${VERSION_NAME}",
  "versionCode": ${VERSION_CODE},
  "downloadUrl": "${DOWNLOAD_URL}",
  "sha256": "${SHA256}",
  "sizeBytes": ${SIZE_BYTES},
  "releaseNotes": "${RELEASE_NOTES}"
}
EOF

echo "✓ 已生成:"
echo "  • ${OUT_APK} (${SIZE_BYTES} bytes)"
echo "  • ${OUT_ZIP} (防微信后缀重命名首装包)"
echo "  • SHA-256: ${SHA256}"
echo "  • ota-manifest.json"

if [[ "${MODE}" == "serve-lan" ]]; then
  LAN_IP="$(ipconfig getifaddr en0 2>/dev/null || ipconfig getifaddr en1 2>/dev/null || echo "127.0.0.1")"
  MANIFEST_URL="http://${LAN_IP}:${PORT}/ota-manifest.json"
  echo ""
  echo "▶ [3/3] 启动 Mac 局域网无线 OTA 更新源: ${MANIFEST_URL}"
  echo "  手机端首次绑定仅需执行: oms clip set '${MANIFEST_URL}' 并在浏览器点「从剪贴板导入」"
  exec python3 -m http.server "${PORT}" --bind 0.0.0.0
elif [[ "${MODE}" == "publish-github" ]]; then
  echo ""
  echo "▶ [3/3] 发布 v${VERSION_NAME} 至 GitHub Releases (${GITHUB_REPO})..."
  if ! gh repo view "${GITHUB_REPO}" >/dev/null 2>&1; then
    echo "  仓库 ${GITHUB_REPO} 尚不存在，正在创建公开 Release 仓库..."
    gh repo create "${GITHUB_REPO}" --public --description "青简浏览器 OmsBrowser - Android AI Browser Release Channel"
  fi
  NOTES_BODY="$(printf "%s\n\nSHA-256: \`%s\`" "${RELEASE_NOTES}" "${SHA256}")"
  if gh release view "v${VERSION_NAME}" --repo "${GITHUB_REPO}" >/dev/null 2>&1; then
    gh release upload "v${VERSION_NAME}" "${OUT_APK}" ota-manifest.json --clobber --repo "${GITHUB_REPO}"
    gh release edit "v${VERSION_NAME}" --notes "${NOTES_BODY}" --repo "${GITHUB_REPO}"
  else
    gh release create "v${VERSION_NAME}" "${OUT_APK}" ota-manifest.json \
      --title "青简浏览器 v${VERSION_NAME}" \
      --notes "${NOTES_BODY}" \
      --repo "${GITHUB_REPO}"
  fi
  echo "✓ 已发布至 https://github.com/${GITHUB_REPO}/releases/tag/v${VERSION_NAME}"
fi
