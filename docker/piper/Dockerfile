FROM python:3.12-slim

RUN pip install --no-cache-dir piper-tts

# One voice. Browse others at https://huggingface.co/rhasspy/piper-voices
ARG VOICE_PATH=en/en_US/lessac/medium
ARG VOICE_NAME=en_US-lessac-medium
RUN mkdir -p /voices && python -c "\
import urllib.request as u; \
base='https://huggingface.co/rhasspy/piper-voices/resolve/main/${VOICE_PATH}/${VOICE_NAME}'; \
u.urlretrieve(base + '.onnx', '/voices/voice.onnx'); \
u.urlretrieve(base + '.onnx.json', '/voices/voice.onnx.json')"

WORKDIR /app
COPY server.py .
RUN useradd --system piper
USER piper
ENV PIPER_MODEL=/voices/voice.onnx
EXPOSE 5000
CMD ["python", "server.py"]
