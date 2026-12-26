FROM python:3.12-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 HOME=/tmp \
    YOLO_CONFIG_DIR=/tmp YOLO_AUTOINSTALL=false OMP_NUM_THREADS=2 OPENBLAS_NUM_THREADS=1
RUN apt-get update && apt-get install -y --no-install-recommends libgl1 libglib2.0-0 libgomp1 \
    && rm -rf /var/lib/apt/lists/* \
    && python -m pip install --no-cache-dir torch==2.8.0 torchvision==0.23.0 --index-url https://download.pytorch.org/whl/cpu \
    && python -m pip install --no-cache-dir numpy==2.2.6 ultralytics==8.3.241 onnx==1.20.1 onnxruntime==1.24.4
WORKDIR /app
COPY server.py convert.py tcn.py lstm.py informer.py ./
USER 65534:65534
ENTRYPOINT ["python", "/app/server.py"]
