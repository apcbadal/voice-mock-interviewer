# whisper.cpp HTTP server, compiled for the CPU it is built on.
# Build it ON the OCI VM (docker compose build does this) so NEON/dotprod optimisations match.
FROM ubuntu:24.04 AS build
ARG WHISPER_REF=master
RUN apt-get update \
    && apt-get install -y --no-install-recommends build-essential cmake git ca-certificates curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /src
RUN git clone --depth 1 --branch ${WHISPER_REF} https://github.com/ggml-org/whisper.cpp.git .
RUN cmake -B build -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
    && cmake --build build -j"$(nproc)" --config Release --target whisper-server

# small.en quantised: good accuracy/speed balance on 2 Arm cores.
# Faster but less accurate: base.en-q5_1. More accurate but slow: medium.en-q5_0.
ARG WHISPER_MODEL=small.en-q5_1
RUN mkdir -p /models \
    && curl -fL -o /models/model.bin \
       "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-${WHISPER_MODEL}.bin"

FROM ubuntu:24.04
RUN apt-get update \
    && apt-get install -y --no-install-recommends libgomp1 curl \
    && rm -rf /var/lib/apt/lists/*
COPY --from=build /src/build/bin/whisper-server /usr/local/bin/whisper-server
COPY --from=build /models/model.bin /models/model.bin
ENV WHISPER_THREADS=2
EXPOSE 8080
CMD ["sh", "-c", "exec whisper-server -m /models/model.bin -t ${WHISPER_THREADS} -l en --host 0.0.0.0 --port 8080"]
