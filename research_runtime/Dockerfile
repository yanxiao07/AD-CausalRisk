FROM python:3.12-slim

RUN apt-get update \
    && apt-get install -y --no-install-recommends libgomp1 ca-certificates \
    && rm -rf /var/lib/apt/lists/*

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONPATH=/app

WORKDIR /app
COPY research_runtime/requirements.lock /tmp/requirements.lock
RUN pip install --no-cache-dir -r /tmp/requirements.lock \
    && rm -f /tmp/requirements.lock

COPY research_runtime /app/research_runtime
COPY python_service /app/python_service
COPY adni_algorithm_candidates.py /app/adni_algorithm_candidates.py

RUN groupadd --system app \
    && useradd --system --gid app --uid 10001 --home-dir /app app \
    && mkdir -p /data/snapshots \
    && chown -R app:app /app /data

USER app
EXPOSE 16301
CMD ["python", "-B", "-m", "research_runtime.dynamic_host", "--host", "0.0.0.0", "--port", "16301"]
