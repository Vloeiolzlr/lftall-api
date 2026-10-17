# 운영 앱 이미지 (8-2). 만들기: docker build -t lftall-api .
# 1단계(build): 소스로 jar 만들기 (JDK) → 2단계: jar 만 실행 (JRE 라 더 작음)
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
COPY src src
# 테스트는 PC 에서 ./gradlew test 로 따로 돌림 (여기선 Docker 안이라 Testcontainers 못 씀)
# --mount=type=cache: 받은 라이브러리를 다음 빌드에서 다시 씀 (빌드가 빨라짐)
RUN --mount=type=cache,target=/root/.gradle \
    chmod +x gradlew && ./gradlew --no-daemon bootJar -x test

FROM eclipse-temurin:25-jre
WORKDIR /app
# root 말고 일반 사용자로 실행
RUN useradd --system --uid 1001 lftall
COPY --from=build /src/build/libs/*.jar app.jar
USER lftall
ENV TZ=UTC
# 메모리: 컨테이너 한도(compose 의 mem_limit)의 75% 까지 힙으로 씀
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75"
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
