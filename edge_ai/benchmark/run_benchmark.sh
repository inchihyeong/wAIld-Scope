#!/bin/bash
# c vs e 엔진 벤치마크 오케스트레이터.
# 모델별로 완전히 독립된 `docker run` 프로세스에서 bench_engine.py를 실행하고,
# 그 구간 동안 호스트에서 tegrastats를 병행 로깅해 피크 메모리/GPU 사용률을 잡는다.
# 한 모델이 컨테이너째로 OOM-kill 되어도(exit code != 0) 다음 모델 측정은 그대로 진행된다.
set -uo pipefail

cd ~/aiot
RESULTS_DIR=benchmark/results
mkdir -p "$RESULTS_DIR"

WARMUP=10
SAMPLES=50

# name -> "model_path:imgsz"
declare -A MODELS=(
  ["c-fp32-640-original"]="MDV6-yolov10-c.engine:640"
  ["c-fp16-640"]="benchmark/weights/MDV6-yolov10-c-fp16.engine:640"
  ["e-fp16-1280"]="benchmark/weights/MDV6-yolov10-e-1280.engine:1280"
)
ORDER=("c-fp32-640-original" "c-fp16-640" "e-fp16-1280")

run_one () {
  local name=$1 model=$2 imgsz=$3
  local teglog="$RESULTS_DIR/tegrastats_${name}.log"
  local outlog="$RESULTS_DIR/run_${name}.log"
  rm -f "$teglog" "$outlog"

  tegrastats --interval 200 --logfile "$teglog" &
  local teg_pid=$!
  sleep 0.5

  docker run --rm --runtime nvidia --ipc=host \
    -v ~/aiot:/workspace -w /workspace \
    ultralytics/ultralytics:latest-jetson-jetpack6 \
    python3 benchmark/bench_engine.py "$model" --imgsz "$imgsz" --warmup "$WARMUP" --samples "$SAMPLES" \
    > "$outlog" 2>&1
  local exit_code=$?

  sleep 0.5
  kill "$teg_pid" 2>/dev/null
  wait "$teg_pid" 2>/dev/null

  echo "$name|$exit_code|$outlog|$teglog"
}

echo "name|exit_code|outlog|teglog" > "$RESULTS_DIR/manifest.txt"
for name in "${ORDER[@]}"; do
  IFS=":" read -r model imgsz <<< "${MODELS[$name]}"
  echo "=== $name ($model, imgsz=$imgsz) 실행 중 (warmup=$WARMUP, samples=$SAMPLES) ===" >&2
  line=$(run_one "$name" "$model" "$imgsz")
  echo "$line" >> "$RESULTS_DIR/manifest.txt"
  echo "  -> $line" >&2
done

echo "모든 벤치마크 완료. python3 benchmark/analyze_results.py 로 비교표 출력." >&2
