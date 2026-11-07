# 1. Khai báo ARG ở mức GLOBAL (trước tất cả các stage)
ARG BASE_IMAGE=ubuntu:24.04

# Stage 1: Build mã nguồn bằng Maven
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn -B package -Dmaven.test.skip=true

# Stage 2: Runtime Base Image
# 2. Khai báo lại ARG để Stage 2 kế thừa được giá trị từ GLOBAL
ARG BASE_IMAGE
FROM ${BASE_IMAGE}

COPY --from=eclipse-temurin:21-jre /opt/java/openjdk /opt/java/openjdk
ENV JAVA_HOME=/opt/java/openjdk
ENV PATH="${JAVA_HOME}/bin:${PATH}"

RUN set -eux; \
    if command -v apt-get >/dev/null 2>&1; then \
        apt-get update; \
        apt-get install -y --no-install-recommends libpcap0.8 curl iputils-ping bash ca-certificates iproute2; \
        rm -rf /var/lib/apt/lists/*; \
    elif command -v dnf >/dev/null 2>&1; then \
        dnf install -y libpcap iputils bash ca-certificates iproute; \
        dnf clean all; \
    elif command -v microdnf >/dev/null 2>&1; then \
        microdnf install -y libpcap iputils bash ca-certificates iproute; \
        microdnf clean all; \
    elif command -v yum >/dev/null 2>&1; then \
        yum install -y libpcap iputils bash ca-certificates iproute; \
        yum clean all; \
    fi

WORKDIR /app
COPY --from=build /app/target/network-agent-1.0.0-SNAPSHOT.jar agent.jar
COPY demo-entrypoint.sh /app/demo-entrypoint.sh

RUN sed -i 's/\r$//' /app/demo-entrypoint.sh && bash -n /app/demo-entrypoint.sh && chmod +x /app/demo-entrypoint.sh
ENTRYPOINT ["/app/demo-entrypoint.sh"]