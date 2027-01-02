#!/usr/bin/env bash
# 网络电商系统端到端验收：
#   1) smoke_check.py       —— 业务闭环（商品/购物车/订单/评价/优惠券/地址/退款，87 项断言）
#   2) framework_check.py   —— 框架能力全景（认证/授权/脱敏/规则/下推/CAS/可观测，54 项断言）
#   3) concurrency_check.py —— 高并发库存一致性（CAS 乐观锁无超卖）
# 每组测试独立数据目录 + 独立用户文件副本 + 独立端口启动，互不干扰，
# 且动态用户管控（/auth/users）不会污染仓库演示 users.json。
# 产物写入 target/ecommerce-smoke/（已被 .gitignore 忽略）。
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root"

jar="dist/hyperflow-demo.jar"
if [ ! -f "$jar" ]; then
  echo "缺少 $jar，请先执行: mvn -B -DskipTests package && bash scripts/build-runnable-jar.sh" >&2
  exit 1
fi

work="target/ecommerce-smoke/run-$$-$(date +%s)"
classes="$work/classes"
log="$work/server.log"
port="${ECOM_PORT:-18091}"

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) sep=";" ;;
  *) sep=":" ;;
esac

mkdir -p "$classes"
javac --release 21 -cp "$jar" -d "$classes" examples/ecommerce/EcommerceApp.java

# 在干净实例上运行一组测试：$1=组名，$2=端口，$3=测试脚本，其余=脚本参数
run_suite() {
  local name="$1" p="$2" script="$3"; shift 3
  local dir="$work/$name"
  mkdir -p "$dir/data"
  cp examples/ecommerce/users.json "$dir/data/users.json"
  java -Xmx192m -cp "$jar${sep}$classes" EcommerceApp "$p" \
    examples/ecommerce/models.json examples/ecommerce "$dir/data" "$dir/data/users.json" \
    >"$log.$name" 2>&1 &
  local pid=$!
  local ready=0
  for _ in $(seq 1 60); do
    if curl -fsS -m 1 "http://127.0.0.1:$p/health/ready" >/dev/null 2>&1; then
      ready=1; break
    fi
    sleep 0.25
  done
  if [ "$ready" != "1" ]; then
    echo "[$name] 服务启动失败，日志：" >&2
    cat "$log.$name" >&2
    kill "$pid" 2>/dev/null || true
    exit 1
  fi
  echo "=== [$name] 启动于端口 $p ==="
  local rc=0
  python "$script" "$p" 127.0.0.1 "$@" || rc=$?
  kill "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
  if [ "$rc" -ne 0 ]; then
    echo "=== [$name] 失败（退出码 $rc），日志：$log.$name ===" >&2
    exit "$rc"
  fi
  echo "=== [$name] 通过 ==="
}

run_suite "smoke"       "$port" examples/ecommerce/smoke_check.py
run_suite "framework"   "$port" examples/ecommerce/framework_check.py
run_suite "concurrency" "$port" examples/ecommerce/concurrency_check.py --buyers 24 --stock 8

echo "ECOMMERCE_ALL_SUITES_OK"
