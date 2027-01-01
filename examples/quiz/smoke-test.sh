#!/usr/bin/env bash
# 答题系统端到端冒烟：编译 QuizApp → 启动独立实例 → 完整业务闭环校验。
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
data="$work/data"
log="$work/server.log"
port="${QUIZ_PORT:-18090}"
pid=""

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) sep=";" ;;
  *) sep=":" ;;
esac

cleanup() {
  if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
    kill "$pid" 2>/dev/null || true
    wait "$pid" 2>/dev/null || true
  fi
}
trap cleanup EXIT

mkdir -p "$classes" "$data"
javac --release 21 -cp "$jar" -d "$classes" examples/quiz/QuizApp.java

HYPERFLOW_API_TOKEN="quiz-test-token" HYPERFLOW_API_USER="alice" HYPERFLOW_API_TENANT="t1" \
  java -Xmx192m -cp "$jar${sep}$classes" QuizApp "$port" examples/quiz/models.json examples/quiz "$data" >"$log" 2>&1 &
pid=$!

ready=0
for _ in $(seq 1 60); do
  if curl -fsS -m 1 "http://127.0.0.1:$port/health/ready" >/dev/null 2>&1; then
    ready=1
    break
  fi
  sleep 0.25
done
if [ "$ready" != "1" ]; then
  echo "服务启动失败，日志：" >&2
  cat "$log" >&2
  exit 1
fi

python examples/quiz/smoke_check.py "$port" "quiz-test-token"
echo "QUIZ_SMOKE_OK"
