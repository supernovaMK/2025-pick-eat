FROM eclipse-temurin:21-jre

WORKDIR /app

RUN mkdir -p /var/jvm && chmod -R 777 /var/jvm

COPY build/libs/*.jar ./app.jar
COPY agent/opentelemetry-javaagent.jar /otel/opentelemetry-javaagent.jar

EXPOSE 8080

# JVM 옵션을 목적별로 쪼갠다. GC 실험 중 이미지를 다시 빌드하지 않고
# docker-compose 의 environment 로 JVM_GC_OPTS / JVM_MEM_OPTS 만 덮어쓰기 위함이다.

# 힙 크기. Initial == Max 로 고정해 힙 리사이징을 실험 변수에서 제거한다.
# 퍼센트 기준값은 컨테이너 mem_limit 이므로, compose 에 반드시 mem_limit 이 있어야 한다.
ENV JVM_MEM_OPTS="-XX:InitialRAMPercentage=55.0 \
           -XX:MaxRAMPercentage=55.0 \
           -XX:MetaspaceSize=128M \
           -XX:MaxMetaspaceSize=256M"

# GC 알고리즘. 실험 대상이므로 이 변수만 바꿔가며 비교한다.
ENV JVM_GC_OPTS="-XX:+UseG1GC"

# 진단. NativeMemoryTracking 은 5~10% 오버헤드가 있으므로 측정이 끝나면 제거한다.
# 진단 파일은 호스트에 마운트되는 /var/jvm 에 쌓이며, 앱 로그(/var/logs)와 분리해
# alloy 의 로그 수집 대상에 GC 로그가 섞이지 않게 한다.
# RUN_LABEL 을 바꾸면 GC 로그가 실험별로 따로 쌓여 비교가 쉬워진다.
ENV RUN_LABEL="default"
ENV JVM_DIAG_OPTS="-XX:NativeMemoryTracking=summary \
           -XX:+HeapDumpOnOutOfMemoryError \
           -XX:HeapDumpPath=/var/jvm/heapdump.hprof \
           -XX:ErrorFile=/var/jvm/hs_err_pid%p.log"

ENTRYPOINT ["sh", "-c", "java -javaagent:/otel/opentelemetry-javaagent.jar \
    ${JVM_MEM_OPTS} ${JVM_GC_OPTS} ${JVM_DIAG_OPTS} \
    -Xlog:gc*,gc+heap=debug:file=/var/jvm/gc-${RUN_LABEL}.log:time,uptime,level,tags:filecount=5,filesize=5M \
    ${JAVA_OPTS:-} \
    -Dspring.profiles.active=${SPRING_ACTIVE_PROFILE:-dev} -jar /app/app.jar"]
