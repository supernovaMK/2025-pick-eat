#!/usr/bin/env python3
"""GC 로그(JDK 통합 로깅) 파싱해서 알고리즘 비교표를 만든다.

Dockerfile 의 -Xlog 설정(time,uptime,level,tags)으로 남은 로그를 대상으로 한다.
G1 / ParallelGC / SerialGC 모두 같은 형식이라 그대로 비교할 수 있다.

사용법:
    ./gc-report.py /path/to/gc-g1-baseline.log
    ./gc-report.py gc-*.log            # 여러 실험 한 번에 비교

지표 읽는 법:
    p99 / max  높으면 응답 지연 스파이크의 원인이 GC 다.
    총 정지 비율  GC 에 뺏기는 시간의 비율. 낮을수록 처리량이 좋다.
    Full GC    0 이 아니면 힙이 부족하거나 humongous allocation 을 의심한다.
"""

import re
import sys
from pathlib import Path

# 예: [2026-08-15T14:25:50.829+0900][12.345s][info][gc] GC(3) Pause Young (Normal) (G1 Evacuation Pause) 123M->45M(660M) 15.234ms
PAUSE = re.compile(
    r"\[(?P<uptime>[\d.]+)s\]"          # uptime
    r".*?\[gc\s*\]\s*"                  # gc 태그 (하위 태그 gc,heap 등은 제외)
    r"GC\((?P<id>\d+)\)\s+"
    r"Pause\s+(?P<phase>\w+)"
    r"(?P<detail>.*?)\s+"
    r"(?:(?P<before>\d+)M->(?P<after>\d+)M\((?P<total>\d+)M\)\s+)?"
    r"(?P<ms>[\d.]+)ms\s*$"
)
GC_NAME = re.compile(r"\[gc\s*\].*?Using (?P<name>.+?)\s*$")


def percentile(sorted_values, q):
    """선형 보간 없이 nearest-rank. 표본이 적을 때 값을 지어내지 않는다."""
    if not sorted_values:
        return 0.0
    rank = max(1, int(round(q / 100.0 * len(sorted_values))))
    return sorted_values[min(rank, len(sorted_values)) - 1]


def parse(path):
    pauses, full_pauses, gc_name, last_uptime = [], [], "unknown", 0.0
    heap_after = []

    with open(path, encoding="utf-8", errors="replace") as f:
        for line in f:
            name = GC_NAME.search(line)
            if name:
                gc_name = name.group("name")
                continue

            m = PAUSE.search(line)
            if not m:
                continue

            ms = float(m.group("ms"))
            last_uptime = max(last_uptime, float(m.group("uptime")))

            # Remark / Cleanup 은 G1 에만 있는 짧은 정지라 young/full 과 섞지 않는다.
            phase = m.group("phase")
            if phase == "Full":
                full_pauses.append(ms)
            elif phase == "Young":
                pauses.append(ms)

            if m.group("after"):
                heap_after.append(int(m.group("after")))

    return {
        "path": Path(path).name,
        "gc": gc_name,
        "young": sorted(pauses),
        "full": sorted(full_pauses),
        "uptime": last_uptime,
        "heap_after": heap_after,
    }


def summarize(r):
    young, full = r["young"], r["full"]
    total_pause = sum(young) + sum(full)
    uptime_ms = r["uptime"] * 1000
    return {
        "실험": r["path"],
        "GC": r["gc"],
        "young 횟수": len(young),
        "young p50": percentile(young, 50),
        "young p99": percentile(young, 99),
        "young max": max(young) if young else 0.0,
        "Full 횟수": len(full),
        "Full max": max(full) if full else 0.0,
        "총 정지(ms)": total_pause,
        "정지 비율(%)": (total_pause / uptime_ms * 100) if uptime_ms else 0.0,
        "GC 후 힙 평균(M)": (sum(r["heap_after"]) / len(r["heap_after"])) if r["heap_after"] else 0.0,
    }


def main(paths):
    rows = []
    for p in paths:
        r = parse(p)
        if not r["young"] and not r["full"]:
            print(f"경고: {p} 에서 GC 정지 기록을 찾지 못했습니다. "
                  f"-Xlog 설정과 부하 여부를 확인하세요.", file=sys.stderr)
            continue
        rows.append(summarize(r))

    if not rows:
        return 1

    cols = list(rows[0].keys())
    widths = [max(len(c), *(len(fmt(r[c])) for r in rows)) for c in cols]

    print(" | ".join(c.ljust(w) for c, w in zip(cols, widths)))
    print("-+-".join("-" * w for w in widths))
    for r in rows:
        print(" | ".join(fmt(r[c]).ljust(w) for c, w in zip(cols, widths)))

    print("\n판정 기준")
    print("  - young p99 / max 가 낮은 쪽이 응답 지연에 유리하다.")
    print("  - 정지 비율이 낮은 쪽이 처리량에 유리하다.")
    print("  - Full 횟수가 0 이 아니면 힙 크기나 humongous allocation 을 먼저 의심한다.")
    return 0


def fmt(v):
    if isinstance(v, float):
        return f"{v:.2f}"
    return str(v)


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(2)
    sys.exit(main(sys.argv[1:]))
