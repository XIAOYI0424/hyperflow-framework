#!/usr/bin/env bash
# 在线答题系统端到端验收：编译 QuizApp → 在干净实例上运行各验收套件。
# 用户目录使用独立副本（动态用户管控 /auth/users 会持久化写回，避免污染仓库演示文件）。
# 产物与临时数据写入 target/quiz-smoke/（已被 .gitignore 忽略），运行结束仅停止进程。
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root"

jar="dist/hyperflow-demo.jar"
if [ ! -f "$jar" ]; then
  echo "缺少 $jar，请先执行: mvn -B -DskipTests package && bash scripts/build-runnable-jar.sh" >&2
  exit 1
fi

work="target/quiz-smoke/run-$$-$(date +%s)"
classes="$work/classes"
log="$work/server.log"
port="${QUIZ_PORT:-18090}"
server_pid=""

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) sep=";" ;;
  *) sep=":" ;;
esac

mkdir -p "$classes"
javac --release 21 -cp "$jar" -d "$classes" examples/quiz/QuizApp.java

start_server() {
  local name="$1" p="$2" dir="$3"
  java -Xmx192m -cp "$jar${sep}$classes" QuizApp "$p" \
    examples/quiz/models.json examples/quiz "$dir" "$dir/users.json" \
    >"$log.$name" 2>&1 &
  server_pid=$!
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
    kill "$server_pid" 2>/dev/null || true
    server_pid=""
    exit 1
  fi
  echo "=== [$name] 启动于端口 $p ==="
}

stop_server() {
  if [ -n "$server_pid" ] && kill -0 "$server_pid" 2>/dev/null; then
    kill "$server_pid" 2>/dev/null || true
    wait "$server_pid" 2>/dev/null || true
  fi
  server_pid=""
}

# $1=组名，$2=端口，$3=测试脚本，其余=脚本参数
run_suite() {
  local name="$1" p="$2" script="$3"; shift 3
  local dir="$work/$name/data"
  mkdir -p "$dir"
  cp examples/quiz/users.json "$dir/users.json"
  start_server "$name" "$p" "$dir"
  local rc=0
  python "$script" "$p" 127.0.0.1 "$@" || rc=$?
  stop_server
  if [ "$rc" -ne 0 ]; then
    echo "=== [$name] 失败（退出码 $rc），日志：$log.$name ===" >&2
    exit "$rc"
  fi
  echo "=== [$name] 通过 ==="
}

run_suite "smoke" "$port" examples/quiz/smoke_check.py

echo "QUIZ_SMOKE_OK"
