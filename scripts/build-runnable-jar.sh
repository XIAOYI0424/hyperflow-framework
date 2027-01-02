#!/usr/bin/env bash
# 组装可运行单 jar：聚合默认模块 target/classes（若已执行 -Pprod-adapters，也一并包含生产适配器类），
# 入口 Main-Class 为 HyperFlowServer；产物 dist/hyperflow-demo.jar（零第三方运行时依赖）。
# 直接用 jar -C 合并各模块编译产物，不创建/删除临时目录，避免 Windows 文件锁与批量删除限制。
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"

modules="framework-domain framework-spi framework-stability framework-control framework-metadata framework-action framework-adapters"
for m in $modules; do
  if [ ! -d "$m/target/classes" ]; then
    echo "缺少编译产物 $m/target/classes，请先执行 mvn -B -DskipTests package 或 mvn -B verify" >&2
    exit 1
  fi
done

out="$root/dist"
mkdir -p "$out"

args=(--create --file "$out/hyperflow-demo.jar"
      --main-class io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowServer)
for m in $modules; do
  args+=(-C "$m/target/classes" .)
done
if [ -d framework-adapters-prod/target/classes ]; then
  args+=(-C framework-adapters-prod/target/classes .)
fi
jar "${args[@]}"
echo "built dist/hyperflow-demo.jar ($(du -h "$out/hyperflow-demo.jar" | cut -f1))"
