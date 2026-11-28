#!/usr/bin/env bash
set -euo pipefail

# One-command helper on Mac to push Gemini / OpenAI API Key + Proxy Subscription to phone clipboard
# via OneMoreStep (`oms clip set`), ready for 1-tap import in OmsBrowser Settings!

GEMINI_KEY="${GEMINI_API_KEY:-}"
SUB_URL="${OMS_SUBSCRIPTION_URL:-}"
MODEL_NAME="${OMS_BROWSER_MODEL:-gemini-4-hydrogen}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --gemini-key)
      GEMINI_KEY="${2:-}"
      shift 2
      ;;
    --sub-url)
      SUB_URL="${2:-}"
      shift 2
      ;;
    --model)
      MODEL_NAME="${2:-gemini-4-hydrogen}"
      shift 2
      ;;
    *)
      echo "用法: $0 [--gemini-key AIza...] [--sub-url https://...] [--model gemini-4-hydrogen]"
      exit 1
      ;;
  esac
done

# Auto-discover GEMINI_API_KEY from ~/.one_more_step/wechat/.env if not passed explicitly
if [[ -z "${GEMINI_KEY}" && -f "${HOME}/.one_more_step/wechat/.env" ]]; then
  GEMINI_KEY="$(grep -E '^GEMINI_API_KEY=' "${HOME}/.one_more_step/wechat/.env" | head -n 1 | cut -d'=' -f2- | tr -d '"' | tr -d "'" || true)"
fi

if [[ -z "${GEMINI_KEY}" && -z "${SUB_URL}" ]]; then
  echo "✗ 未提供 --gemini-key 或 --sub-url，且未在 ~/.one_more_step/wechat/.env 中发现 GEMINI_API_KEY"
  exit 1
fi

PAYLOAD="$(python3 - "${GEMINI_KEY}" "${SUB_URL}" "${MODEL_NAME}" <<'PY'
import json, sys
key, sub, model = sys.argv[1], sys.argv[2], sys.argv[3]
obj = {"otaGithubRepo": "dqrcsc/oms-browser"}
if key:
    obj["provider"] = "GEMINI" if key.startswith("AIza") else "OPENAI_COMPAT"
    obj["apiKey"] = key
    obj["model"] = model
if sub:
    obj["subscriptionUrl"] = sub
print(json.dumps(obj, ensure_ascii=False))
PY
)"

oms clip set "${PAYLOAD}"
echo "✓ 已将加密配置包同步至手机剪贴板！打开「青简浏览器 → 右上角 ⚙️ 设置 → 从剪贴板一键导入」即可生效。"
