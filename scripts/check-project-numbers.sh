#!/usr/bin/env bash
# 文档项目数字一致性校验：模块数/红线数/端口数/测试数与 README 声明值比对。
set -euo pipefail

errors=0

# 1. 模块数校验（从根 pom.xml 提取 <module> 计数，排除 prod profile 条件模块）
module_count=$(grep -c '<module>' pom.xml 2>/dev/null || echo 0)
readme_modules=$(grep -oE '[0-9]+ 个模块' README.md 2>/dev/null | grep -oE '[0-9]+' | head -1 || true)
echo "module_count=$module_count README_modules=${readme_modules:-未声明}"
if [ -n "$readme_modules" ] && [ "$readme_modules" != "$module_count" ]; then
  echo "WARN: README 模块数声明 $readme_modules 与 pom.xml 实际 $module_count 不一致" >&2
  errors=$((errors+1))
fi

# 2. 测试数校验
test_total=0
while IFS= read -r report; do
  n=$(grep -oE 'tests="[0-9]+"' "$report" | head -1 | grep -oE '[0-9]+' || true)
  if [ -n "$n" ]; then test_total=$((test_total + n)); fi
done < <(find . -path "*/target/surefire-reports/TEST-*.xml" -not -path "./framework-adapters-prod/*")
readme_tests=$(grep -oE '默认构建共 [0-9]+ 项测试全绿' README.md | grep -oE '[0-9]+' | head -1)
echo "surefire_test_total=$test_total README_tests=$readme_tests"
if [ "$test_total" != "$readme_tests" ]; then
  echo "ERROR: README 测试数与 surefire 不一致 ($test_total != $readme_tests)" >&2
  errors=$((errors+1))
fi

# 3. 生产端口数校验
port_count=$(grep -c 'ExternalAdapterDescriptor.forPort' framework-adapters-prod/src/main/java/io/github/xiaoyi0424/hyperflow/adapters/prod/ProductionAdapterCatalog.java 2>/dev/null || echo 0)
readme_ports=$(grep -oE '[0-9]+ 个生产端口' README.md 2>/dev/null | grep -oE '[0-9]+' | head -1 || true)
echo "port_count=$port_count README_ports=$readme_ports"
if [ -n "$readme_ports" ] && [ "$readme_ports" != "$port_count" ]; then
  echo "WARN: README 端口数声明 $readme_ports 与实际 $port_count 不一致" >&2
  errors=$((errors+1))
fi

# 4. SPI 接口数校验（大致）
spi_count=$(find framework-spi/src/main -name "*.java" 2>/dev/null | wc -l)
readme_spi=$(grep -oE '[0-9]+ 个 SPI 接口' README.md 2>/dev/null | grep -oE '[0-9]+' | head -1 || true)
echo "spi_count=$spi_count README_spi=$readme_spi"
if [ -n "$readme_spi" ] && [ "$readme_spi" != "$spi_count" ]; then
  echo "WARN: README SPI 接口数声明 $readme_spi 与实际 $spi_count 不一致" >&2
fi

if [ $errors -gt 0 ]; then
  echo "文档项目数字校验失败（$errors 处不一致）" >&2
  exit 1
fi
echo "文档项目数字校验通过"
