#!/usr/bin/env bash
# 推送/提 PR 前脱敏门禁：扫描全部受版本控制文件，拒绝夹带本机/内网环境信息或真实凭据。
# 演示用例的公开测试口令（examples/*/users.json、README.md 中标注的 demo 账号）不在此列；
# 密钥库框架-adapters/src/test/resources/hf-test-keystore.p12 为自签测试夹具，口令在文档中明确标注为测试用。
set -euo pipefail

patterns='(10\.[0-9]+\.[0-9]+\.[0-9]+|192\.168\.[0-9]+\.[0-9]+|172\.(1[6-9]|2[0-9]|3[01])\.[0-9]+\.[0-9]+)'
patterns+='|(ssh -p [0-9]+|[A-Za-z]:[/\\]Users[/\\]|[A-Za-z]:[/\\]15936[/\\]|/15936/)'
patterns+='|(BEGIN [A-Z ]*PRIVATE KEY|hf-[0-9a-f]{40,}|ghp_[A-Za-z0-9_-]{20,}|AKIA[0-9A-Z]{16}|xox[baprs]-[A-Za-z0-9-]{20,})'
patterns+='|([A-Za-z0-9._%+-]+@(qq\.com|163\.com|gmail\.com|foxmail\.com))'

# 排除：10.0.0.1 为测试夹具占位上游地址；本脚本自身包含脱敏正则字面量
if hits=$(git ls-files -z | xargs -0 grep -InE "$patterns" 2>/dev/null \
    | grep -v '10\.0\.0\.1' | grep -v '^scripts/check-sanitize.sh:' || true); then
  if [ -n "$hits" ]; then
    echo "ERROR: 检测到疑似本机/内网环境信息或真实凭据，推送前必须脱敏：" >&2
    echo "$hits" | head -30 >&2
    exit 1
  fi
fi
echo "脱敏门禁通过：未发现内网 IP、SSH 端口、个人路径、私钥或真实令牌"
