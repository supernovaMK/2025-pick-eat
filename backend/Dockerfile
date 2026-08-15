FROM eclipse-temurin:21-jre

WORKDIR /app

RUN mkdir -p /var/jvm && chmod -R 777 /var/jvm

COPY build/libs/*.jar ./app.jar
COPY agent/opentelemetry-javaagent.jar /otel/opentelemetry-javaagent.jar

EXPOSE 8080

# /var/jvm 은 호스트에 마운트되는 JVM 진단 디렉토리다.
# 앱 로그(/var/logs)와 분리해서 alloy 의 로그 수집 대상에 GC 로그가 섞이지 않게 한다.
#
# NativeMemoryTracking: 힙 외 영역(Metaspace, code cache, 스레드 스택 등) 실사용량 측정용.
#   측정이 끝나면 제거한다. 5~10% 성능 오버헤드가 있다.
# GC 알고리즘/힙 크기는 측정 결과가 나오기 전까지 기존 값을 유지한다.
ENV JAVA_OPTS="-XX:InitialRAMPercentage=70.0 \
           -XX:MaxRAMPercentage=70.0 \
           -XX:MetaspaceSize=128M \
           -XX:MaxMetaspaceSize=256M \
           -XX:+UseG1GC \
           -XX:NativeMemoryTracking=summary \
           -XX:+HeapDumpOnOutOfMemoryError \
           -XX:HeapDumpPath=/var/jvm/heapdump.hprof \
           -XX:ErrorFile=/var/jvm/hs_err_pid%p.log \
           -Xlog:gc*,gc+heap=debug:file=/var/jvm/gc.log:time,uptime,level,tags:filecount=5,filesize=5M"

ENTRYPOINT ["sh", "-c", "java -javaagent:/otel/opentelemetry-javaagent.jar ${JAVA_OPTS:-} -Dspring.profiles.active=${SPRING_ACTIVE_PROFILE:-dev} -jar /app/app.jar"]
