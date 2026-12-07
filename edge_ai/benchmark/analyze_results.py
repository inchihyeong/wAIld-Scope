#!/usr/bin/env python3
"""run_benchmark.sh 결과(manifest.txt + run_*.log + tegrastats_*.log)를 파싱해 비교표를 출력."""
import json
import re
from pathlib import Path

RESULTS_DIR = Path(__file__).parent / "results"


def parse_bench_output(path):
    text = Path(path).read_text()
    for line in text.splitlines():
        if line.startswith("BENCH_RESULT_JSON:"):
            return json.loads(line[len("BENCH_RESULT_JSON:"):])
    return None


def parse_tegrastats_peak(path):
    gr3d, ram = [], []
    p = Path(path)
    if not p.exists():
        return None, None, 0
    for line in p.read_text().splitlines():
        m = re.search(r"RAM (\d+)/", line)
        if m:
            ram.append(int(m.group(1)))
        m = re.search(r"GR3D_FREQ (\d+)%", line)
        if m:
            gr3d.append(int(m.group(1)))
    return (max(ram) if ram else None, max(gr3d) if gr3d else None, len(ram))


def main():
    manifest = RESULTS_DIR / "manifest.txt"
    if not manifest.exists():
        print(f"manifest 없음: {manifest} (먼저 run_benchmark.sh 실행 필요)")
        return

    rows = []
    for line in manifest.read_text().splitlines()[1:]:
        if not line.strip():
            continue
        name, exit_code, outlog, teglog = line.split("|")
        bench = parse_bench_output(outlog)
        peak_ram, peak_gpu, n_samples = parse_tegrastats_peak(teglog)
        oom_suspected = (exit_code != "0") and not (bench and bench.get("load_success"))
        rows.append(dict(
            name=name, exit_code=exit_code, oom_suspected=oom_suspected,
            bench=bench or {}, peak_ram_mb=peak_ram, peak_gpu_pct=peak_gpu,
            teg_samples=n_samples,
        ))

    if rows:
        b0 = rows[0]["bench"]
        print(f"측정 조건: warmup={b0.get('warmup_rounds','?')}회, sample={b0.get('sample_count','?')}회 "
              f"(공용 정지이미지 반복 추론, tegrastats interval=200ms)\n")

    header = f'{"모델":24} {"imgsz":6} {"로드":6} {"로드시간":9} {"FPS":8} {"ms/frame":10} {"피크RAM":9} {"피크GPU":8} {"OOM 의심"}'
    print(header)
    print("-" * len(header))
    for r in rows:
        b = r["bench"]
        load_ok = "성공" if b.get("load_success") else "실패"
        load_time = f'{b["load_time_s"]}s' if b.get("load_time_s") is not None else "-"
        fps = b.get("avg_fps", "-")
        ms = b.get("avg_ms", "-")
        imgsz = b.get("imgsz", "-")
        ram = f'{r["peak_ram_mb"]}MB' if r["peak_ram_mb"] else "-"
        gpu = f'{r["peak_gpu_pct"]}%' if r["peak_gpu_pct"] else "-"
        oom = "예" if r["oom_suspected"] else "아니오"
        print(f'{r["name"]:24} {imgsz!s:6} {load_ok:6} {load_time:9} {fps!s:8} {ms!s:10} {ram:9} {gpu:8} {oom}')
        if b.get("error"):
            print(f'   └ error: {b["error"]}')
        if r["exit_code"] != "0":
            print(f'   └ container exit_code={r["exit_code"]} (0이 아니면 프로세스가 비정상 종료 — OOM-kill 가능성)')


if __name__ == "__main__":
    main()
