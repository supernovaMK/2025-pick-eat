# JVM 튜닝 런북 (prod: 2 vCPU / 2GB, arm64)

목표: GC 정지 시간과 메모리 사용량 개선. **측정 → 예산 확정 → GC 비교** 순서로 진행한다.

## 0. 왜 지금 GC 튜닝부터 하면 안 되는가

`docker-compose.prod.yml` 의 백엔드 서비스에는 `mem_limit` / `deploy.resources.limits` 가 없다.
따라서 `-XX:MaxRAMPercentage=70.0` 이 참조하는 값은 컨테이너 할당량이 아니라 **호스트 전체 RAM(2GB)** 이다.

```
컨테이너당 최대 힙 = 2048MB × 70% ≈ 1434MB
blue + green 동시 기동 = 2868MB  ← 물리 메모리의 140%
```

`InitialRAMPercentage=70` 은 주소 공간만 미리 커밋하고 실제 페이지는 접근 시점에 할당되므로
기동 직후 바로 죽지는 않는다. 문제는 그 다음이다.

> **힙 상한(1434MB)이 물리 메모리보다 크면, JVM 은 스스로 메모리 압박을 느끼지 못한다.**
> GC 가 "힙이 부족하니 회수해야겠다" 고 판단하기 전에 커널의 OOM Killer 가 먼저 컨테이너를 죽인다.

이 상태에서는 어떤 GC 알고리즘을 골라도 효과를 측정할 수 없다. 힙 상한을 물리 현실 아래로
내리는 것이 GC 튜닝의 선행 조건이다.

## 1. 메모리 예산 (2GB 기준)

| 항목 | 추정치 |
| --- | --- |
| 물리 메모리 (커널 제외 가용) | ~1950 MiB |
| OS + dockerd | ~250 MiB |
| GitHub self-hosted runner (배포 중 스파이크) | ~150 MiB |
| alloy | ~120 MiB |
| nginx | ~30 MiB |
| **백엔드 컨테이너 가용 총량** | **~1400 MiB** |

blue-green 으로 두 컨테이너가 겹치는 순간, 컨테이너당 예산은 **~700 MiB** 다.

JVM 한 개가 700 MiB 안에서 써야 하는 항목 (OTel javaagent 포함 추정):

| 영역 | 추정 |
| --- | --- |
| Heap | ? (측정 후 결정) |
| Metaspace + compressed class space | ~150 MiB (OTel agent 로 클래스 수 증가) |
| Code cache | ~50 MiB (agent 계측으로 증가) |
| 스레드 스택 | ~25 MiB (tomcat 32 + hikari 20 + otel + 기타) |
| GC 자료구조 | G1 ~30 MiB / Serial ~5 MiB |
| Direct buffer (Lettuce, Tomcat NIO) | ~30 MiB |
| JVM 내부 malloc | ~40 MiB |
| **힙 외 합계** | **~325 MiB** |

→ 힙에 쓸 수 있는 양은 **약 350 MiB**. 여유가 거의 없다.
이 추정치를 실측으로 바꾸는 것이 2단계다.

## 2. 측정 (먼저 dev 에서)

`Dockerfile` 에 `-XX:NativeMemoryTracking=summary` 와 상세 GC 로그를 추가해 두었다.
진단 파일은 앱 로그와 분리된 `/var/jvm` (호스트 `./data/springboot/jvm/{blue,green}`) 에 쌓인다.

### 2-1. 힙 외 메모리 실측

```bash
docker exec backend-blue jcmd 1 VM.native_memory summary
```

`Metaspace`, `Code`, `Thread`, `GC`, `Internal` 의 `committed` 값을 위 표와 대조한다.
특히 Metaspace 실측값이 나오면 `MaxMetaspaceSize` 를 근거 있게 정할 수 있다.

### 2-2. 컨테이너 실제 RSS

```bash
docker stats --no-stream backend-blue backend-green
```

### 2-3. JVM 이 인식한 값 확인 (mem_limit 적용 전후 비교)

```bash
docker exec backend-blue java -XX:+PrintFlagsFinal -version | grep -E "MaxHeapSize|InitialHeapSize|UseG1GC|UseSerialGC|UseParallelGC|ParallelGCThreads|G1HeapRegionSize|ThreadStackSize"
```

### 2-4. GC 지표 (이미 수집 중)

actuator prometheus 엔드포인트가 열려 있고 alloy 가 수집하므로 Grafana 에서 바로 본다.

- `jvm_memory_used_bytes{area="heap"}` / `{id="Metaspace"}`
- `jvm_gc_pause_seconds_max`, `jvm_gc_pause_seconds_count`
- `rate(jvm_gc_pause_seconds_sum[5m])` — GC 에 쓰는 CPU 비율

원본 GC 로그는 `./data/springboot/jvm/blue/gc.log`.

## 3. 메모리 예산 확정 — 셋 중 하나를 골라야 한다

2GB 에서 blue-green + OTel javaagent 를 모두 유지하면 컨테이너당 640 MiB 밖에 못 준다.
힙 외 추정치가 ~325 MiB 이므로 힙은 ~315 MiB, 여유분이 사실상 0 이다.

| 안 | 내용 | 컨테이너당 | 힙 | 잃는 것 |
| --- | --- | --- | --- | --- |
| **A** | prod 에서 OTel javaagent 제거 | 640 MiB × 2 | ~380 MiB | 분산 트레이싱 (Tempo). 메트릭·로그는 유지 |
| **B** | blue-green 포기, 순차 배포 | 1200 MiB × 1 | ~700 MiB | 무중단 배포 (수십 초 다운타임) |
| **C** | 인스턴스 4GB 로 증설 | 1400 MiB × 2 | ~900 MiB | 비용 |

A 는 Metaspace 를 ~150 → ~90 MiB 로, code cache 도 함께 줄인다.
B 는 단일 JVM 에 넉넉한 힙을 주므로 GC 튜닝 효과가 가장 잘 드러난다.

## 4. GC 알고리즘 — 현재 G1 은 이 스펙에서 근거가 약하다

G1 은 "큰 힙에서 예측 가능한 짧은 정지" 를 위한 GC 다. 2 vCPU / 수백 MB 힙에서는 장점이 안 나온다.

1. **CPU 경합** — 코어가 2개인데 `ParallelGCThreads=2`, `ConcGCThreads=1` 이 뜬다.
   동시 마킹이 Tomcat 워커(최대 32) 와 같은 2 코어를 두고 경쟁한다.
2. **Humongous allocation** — G1 리전 크기는 `힙/2048`, 최소 1MB.
   힙 320MB → 리전 1MB → humongous 임계값 512KB.
   [S3ImageUploadClient.java:46](../../backend/src/main/java/com/pickeat/backend/wish/infrastructure/S3ImageUploadClient.java) 의
   `RequestBody.fromBytes(file.getBytes())` 는 업로드 1건당 최대 20MB `byte[]` 를 힙에 만든다
   (`spring.servlet.multipart.max-file-size=20MB`).
   이건 20개 리전에 걸친 humongous object 로 **old gen 에 직접 할당**되고, 동시 마킹이나
   Full GC 전까지 회수되지 않는다. 동시 업로드가 몰리면 old gen 이 차고 G1 Full GC(단일 스레드)로 떨어진다.
3. **메타데이터 오버헤드** — remembered set / card table 이 힙의 5~10% 를 추가로 쓴다.
   700MB 예산에서 30MB 는 무시할 수 없다.

### 비교 후보

| GC | 근거 | 예상 |
| --- | --- | --- |
| **SerialGC** | GC 스레드 0개, 메타데이터 최소, 풋프린트 최고 | 300~400MB 힙에서 young 정지 5~20ms. 코어를 뺏지 않음 |
| **ParallelGC** | GC 스레드 2개, 처리량 우선, Full GC 도 병렬 | 처리량 최상, 정지는 Serial 과 비슷하거나 짧음 |
| **G1 (현행)** | 대조군 | 위 3가지 이유로 불리할 것으로 예상 |

> 참고: `mem_limit` 을 1792MB 미만으로 설정하면 JVM 이 "server class machine" 판정에서 빠져
> **기본 GC 가 SerialGC 로 바뀐다.** 지금은 `-XX:+UseG1GC` 가 명시돼 있어 G1 이 유지되지만,
> 이 플래그를 지우면 GC 가 조용히 바뀐다. 어떤 안을 고르든 GC 는 명시적으로 지정한다.

## 5. 실험 절차

`application-stress.properties` 와 `load-test-ci.yml` 이 이미 있으므로 이를 사용한다.

1. dev 환경에 `mem_limit` 적용 → 2단계 측정 재실행 → 힙 외 실측치 확보
2. 실측치로 `MaxRAMPercentage` / `MaxMetaspaceSize` / `ReservedCodeCacheSize` 확정
3. GC 3종(Serial / Parallel / G1)에 대해 동일 부하 시나리오 실행
4. 비교 지표
   - p99 응답 지연 (`http_server_requests_seconds`)
   - GC 총 정지 시간 및 최대 정지 (`jvm_gc_pause_seconds_*`)
   - 컨테이너 RSS 최대치 (`docker stats`)
   - 처리량 (RPS)
5. 승자 확정 후 `-XX:NativeMemoryTracking=summary` 제거 (5~10% 오버헤드)

## 6. 함께 처리할 것

- **[S3ImageUploadClient.java:46](../../backend/src/main/java/com/pickeat/backend/wish/infrastructure/S3ImageUploadClient.java)** —
  `RequestBody.fromBytes(file.getBytes())` 를
  `RequestBody.fromInputStream(file.getInputStream(), file.getSize())` 로 바꾸면
  업로드당 20MB 힙 할당이 사라진다. GC 옵션을 바꾸는 것보다 효과가 확실하다.
- **`docker-compose.prod.yml` 의 `depends_on: mysqldb`** — prod 에는 `mysqldb` 서비스가 없다
  (DB 는 외부 10.0.2.45). Compose v2 에서 `invalid compose project` 로 검증에 실패한다.
- `server.tomcat.threads.max=32` 는 2 코어 기준 타당하다. 스레드 스택까지 줄일 필요는 없어 보인다.
