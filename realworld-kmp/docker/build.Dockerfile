# Gradle and JDK 25 for the jar and the Kotlin/Native program. The Kotlin/Native toolchain (LLVM, sysroot) is downloaded by
# the Gradle plugin into the volume realworld-kmp-konan, never onto the host.
FROM gradle:9.5.0-jdk25-noble
RUN mkdir -p /cache/gradle /cache/konan && chmod 0777 /cache /cache/gradle /cache/konan
ENV GRADLE_USER_HOME=/cache/gradle KONAN_DATA_DIR=/cache/konan HOME=/cache
WORKDIR /work
