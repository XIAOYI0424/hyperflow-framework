#!/usr/bin/env bash
# 文档测试数一致性校验：汇总默认构建各模块 surefire 用例数，与 README 声明值比对。
set -euo pipefail
total=0
while IFS= read -r report; do
  n=$(grep -oE 'tests="[0-9]+"' "$report" | head -1 | grep -oE '[0-9]+' || true)
  if [ -n "$n" ]; then total=$((total + n)); fi
done < <(find . -path "*/target/surefire-reports/TEST-*.xml" -not -path "./framework-adapters-prod/*")
claimed=$(grep -oE '默认构建共 [0-9]+ 项测试全绿' README.md | grep -oE '[0-9]+' | head -1)
echo "surefire_test_total=$total README_claimed=$claimed"
if [ "$total" != "$claimed" ]; then
  echo "ERROR: README 测试数与实际 surefire 报告不一致 ($total != $claimed)" >&2
  exit 1
fi
echo "文档测试数一致性校验通过：$total 项"
