# One image with every toolchain, for the comparison of the build times: Gradle and Kotlin/Native (their downloads are in the
# volumes), native-image with its C compiler, Go and gokt. Gradle and gokt run on the same Temurin 25.
FROM ghcr.io/graalvm/native-image-community:25.0.2
RUN microdnf install -y git-core findutils && microdnf clean all
COPY --from=gradle:9.5.0-jdk25-noble /opt/gradle /opt/gradle
COPY --from=gradle:9.5.0-jdk25-noble /opt/java/openjdk /opt/java/openjdk
COPY --from=golang:1.27.2-bookworm /usr/local/go /usr/local/go
ARG GOKT=v0.22.7-alpha
ENV GRAAL=/usr/lib64/graalvm/graalvm-community-java25 JAVA_HOME=/opt/java/openjdk HOME=/opt/home GOPATH=/opt/home/go \
    GRADLE_USER_HOME=/cache/gradle KONAN_DATA_DIR=/cache/konan GOFLAGS=-modcacherw CGO_ENABLED=0 GOTOOLCHAIN=local \
    PATH=/opt/java/openjdk/bin:/opt/gradle/bin:/usr/local/go/bin:/opt/home/go/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
RUN mkdir -p /opt/home && GOPROXY=direct GONOSUMDB=github.com/CaspianVahagn/gokotlin go install github.com/CaspianVahagn/gokotlin/gokt@$GOKT \
    && gokt setup --version ${GOKT#v}
# One build, only for the Go modules and their version data that it downloads; nothing built stays (the build context is gokt-realworld).
COPY go.mod go.sum gokt.yaml /tmp/warm/
COPY src /tmp/warm/src
RUN cd /tmp/warm && export GONOSUMDB=github.com/CaspianVahagn/gokotlin && gokt --plain build && go build -o program ./gen/cmd/goktrealworld \
    && gokt serve --stop; go clean -cache; rm -rf /tmp/warm /opt/home/.gokt/serve /opt/home/.cache/go-build && chmod -R a+rwX /opt/home
ENTRYPOINT []
