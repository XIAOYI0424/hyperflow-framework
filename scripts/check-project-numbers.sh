#!/usr/bin/env bash
# 文档项目数字一致性校验：模块数/SPI 数/端口数/红线数/测试数与 README 基线比对。
# 与 scripts/check-test-counts.sh 互补，二者均在 CI 中执行。
set -euo pipefail

errors=0

check() {
  local label="$1" actual="$2" claimed="$3"
  echo "${label}: actual=${actual} README=${claimed:-未声明}"
  if [ -z "$claimed" ]; then
    echo "ERROR: README 项目数字基线缺少 ${label} 声明" >&2
    errors=$((errors+1))
  elif [ "$actual" != "$claimed" ]; then
    echo "ERROR: README ${label} 声明 ${claimed} 与实际 ${actual} 不一致" >&2
    errors=$((errors+1))
  fi
}

# 1. 默认模块数（根 pom.xml <module> 计数，prod profile 条件模块不计入）
module_count=$(grep -c '<module>' pom.xml)
# 2. SPI 接口文件数
spi_count=$(find framework-spi/src/main -name "*.java" | wc -l | tr -d ' ')
# 3. 生产端口数（ProductionAdapterCatalog.forPort 计数）
port_count=$(grep -c 'ExternalAdapterDescriptor.forPort' \
  framework-adapters-prod/src/main/java/io/github/xiaoyi0424/hyperflow/adapters/prod/ProductionAdapterCatalog.java)
# 4. ArchUnit 规则测试数（ArchitectureTest 的 @Test 方法数）
rule_count=$(grep -c '@Test' \
  framework-governance/src/test/java/io/github/xiaoyi0424/hyperflow/governance/ArchitectureTest.java)
# 5. 测试数（默认构建各模块 surefire XML，排除 prod profile 模块）
test_total=0
while IFS= read -r report; do
  n=$(grep -oE 'tests="[0-9]+"' "$report" | head -1 | grep -oE '[0-9]+' || true)
  if [ -n "$n" ]; then test_total=$((test_total + n)); fi
done < <(find . -path "*/target/surefire-reports/TEST-*.xml" -not -path "./framework-adapters-prod/*")

# 清理 Markdown 加粗标记后再提取数字
readme_plain=$(tr -d '*' < README.md)
check "模块数" "$module_count" "$(echo "$readme_plain" | grep -oE '默认启用 [0-9]+ 个模块' | grep -oE '[0-9]+' | head -1 || true)"
check "SPI接口数" "$spi_count" "$(echo "$readme_plain" | grep -oE '[0-9]+ 个 SPI 接口' | grep -oE '[0-9]+' | head -1 || true)"
check "生产端口数" "$port_count" "$(echo "$readme_plain" | grep -oE '[0-9]+ 个生产端口' | grep -oE '[0-9]+' | head -1 || true)"
check "ArchUnit规则数" "$rule_count" "$(echo "$readme_plain" | grep -oE '[0-9]+ 条 ArchUnit 架构校验规则' | grep -oE '[0-9]+' | head -1 || true)"
claimed_tests=$(echo "$readme_plain" | grep -oE '默认构建共 [0-9]+ 项测试全绿' | grep -oE '[0-9]+' | head -1 || true)
claimed_prod=$(echo "$readme_plain" | grep -oE '生产 Profile 下 [0-9]+ 项' | grep -oE '[0-9]+' | head -1 || true)
check "测试数" "$test_total" "$claimed_tests"

# 6. README 测试徽章数字（避免 "268 / 297" 这类易被误读为未全过的分数徽章）
badge_default=$(grep -oE 'default%20tests-[0-9]+' README.md | sed -E 's/.*tests-([0-9]+)/\1/' | head -1 || true)
badge_prod=$(grep -oE 'prod%20tests-[0-9]+' README.md | sed -E 's/.*tests-([0-9]+)/\1/' | head -1 || true)
check "默认测试徽章" "$badge_default" "$claimed_tests"
check "生产测试徽章" "$badge_prod" "$claimed_prod"

if [ "$errors" -gt 0 ]; then
  echo "文档项目数字校验失败（${errors} 处不一致）" >&2
  exit 1
fi
echo "文档项目数字校验通过"
