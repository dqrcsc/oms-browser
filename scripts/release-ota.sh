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
SKIP_TESTS="false"
PORT="18680"
GITHUB_REPO="${OMS_BROWSER_GITHUB_REPO:-dqrcsc/oms-browser}"
RELEASE_NOTES=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --skip-build)
      SKIP_BUILD="true"
      shift
      ;;
    --skip-tests)
      SKIP_TESTS="true"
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
      echo "用法: $0 [--skip-build] [--skip-tests] [--serve-lan [port]] [--publish-github [owner/repo]] [--notes '...']"
      exit 1
      ;;
  esac
done

if [[ "${SKIP_BUILD}" != "true" ]]; then
  if [[ "${SKIP_TESTS}" == "true" ]]; then
    echo "▶ [1/3] 构建与青简同签名的 Release APK（已跳过单元测试）..."
    ./scripts/run-gradle.sh assembleRelease --no-daemon
  else
    echo "▶ [1/3] 运行 JVM 单元测试并构建与青简同签名的 Release APK..."
    ./scripts/run-gradle.sh test assembleRelease --no-daemon
  fi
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

if [[ -z "${RELEASE_NOTES}" ]]; then
  RELEASE_NOTES="青简浏览器 v${VERSION_NAME}，详见 CHANGELOG"
fi

# Show which certificate signed the APK: OTA updates and the same-signature IPC permission both
# trust this certificate, so a silent switch to (or from) the debug key must never go unnoticed.
APKSIGNER="$(ls -d "${ANDROID_HOME:-${HOME}/Library/Android/sdk}"/build-tools/*/apksigner 2>/dev/null | tail -n 1 || true)"
if [[ -n "${APKSIGNER}" ]]; then
  CERT_INFO="$("${APKSIGNER}" verify --print-certs "${RAW_APK}" 2>/dev/null || true)"
  CERT_SHA="$(printf '%s\n' "${CERT_INFO}" | awk '/certificate SHA-256 digest:/ {print $NF; exit}')"
  echo "  • 签名证书 SHA-256: ${CERT_SHA:-未知}"
  if printf '%s' "${CERT_INFO}" | grep -q "CN=Android Debug"; then
    echo "  ⚠ 此 APK 使用 Android 调试证书签名。OTA 与同签名 IPC 的信任都依赖该证书，正式分发前请评估迁移到专用发布密钥。"
  fi
  if [[ -n "${OMS_EXPECTED_CERT_SHA256:-}" && "${CERT_SHA}" != "${OMS_EXPECTED_CERT_SHA256}" ]]; then
    echo "✗ 签名证书与 OMS_EXPECTED_CERT_SHA256 不一致，已中止发布"
    exit 1
  fi
elif [[ -n "${OMS_EXPECTED_CERT_SHA256:-}" ]]; then
  echo "✗ 未找到 apksigner，无法校验指定的签名证书" >&2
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

# Build JSON with a real encoder so quotes or newlines in --notes cannot corrupt the manifest.
VERSION_NAME="${VERSION_NAME}" VERSION_CODE="${VERSION_CODE}" DOWNLOAD_URL="${DOWNLOAD_URL}" \
SHA256="${SHA256}" SIZE_BYTES="${SIZE_BYTES}" RELEASE_NOTES="${RELEASE_NOTES}" \
python3 - <<'PY' > ota-manifest.json
import json, os
print(json.dumps({
    "versionName": os.environ["VERSION_NAME"],
    "versionCode": int(os.environ["VERSION_CODE"]),
    "downloadUrl": os.environ["DOWNLOAD_URL"],
    "sha256": os.environ["SHA256"],
    "sizeBytes": int(os.environ["SIZE_BYTES"]),
    "releaseNotes": os.environ["RELEASE_NOTES"],
}, ensure_ascii=False, indent=2))
PY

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
  # Serve only the APK and manifest from a staging directory. Serving the repo root would expose
  # .git/, local.properties and every historical build to the whole LAN.
  SERVE_DIR="$(mktemp -d -t oms-ota)"
  cp -f "${OUT_APK}" ota-manifest.json "${SERVE_DIR}/"
  echo "  仅对外提供: ${OUT_APK}, ota-manifest.json（目录 ${SERVE_DIR}）"
  exec python3 -m http.server "${PORT}" --bind "${LAN_IP}" --directory "${SERVE_DIR}"
elif [[ "${MODE}" == "publish-github" ]]; then
  echo ""
  echo "▶ [3/3] 发布 v${VERSION_NAME} 至 GitHub Releases (${GITHUB_REPO})..."
  if ! gh repo view "${GITHUB_REPO}" >/dev/null 2>&1; then
    echo "  仓库 ${GITHUB_REPO} 尚不存在，正在创建公开 Release 仓库..."
    gh repo create "${GITHUB_REPO}" --public --description "青简浏览器 OmsBrowser - Android AI Browser Release Channel"
  fi
  NOTES_BODY="$(printf "%s\n\nSHA-256: \`%s\`" "${RELEASE_NOTES}" "${SHA256}")"
  if gh release view "v${VERSION_NAME}" --repo "${GITHUB_REPO}" >/dev/null 2>&1; then
    # Replacing a published APK would invalidate SHA-256 values phones have already cached.
    if [[ "${OMS_ALLOW_RELEASE_OVERWRITE:-}" != "1" ]]; then
      echo "✗ v${VERSION_NAME} 已发布。请先提升 versionName/versionCode；确需覆盖时设置 OMS_ALLOW_RELEASE_OVERWRITE=1"
      exit 1
    fi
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
