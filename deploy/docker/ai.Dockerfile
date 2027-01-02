# The private Python service for energy calculations and AI requests. It is not the FastAPI application: no page reaches it.
FROM python:3.12-slim
RUN useradd --system --uid 10001 --no-create-home climatewallah
WORKDIR /app
COPY backend/python/requirements.txt .
RUN --mount=type=cache,target=/root/.cache/pip --mount=type=secret,id=ca,target=/run/ca.crt \
    if [ -s /run/ca.crt ]; then export PIP_CERT=/run/ca.crt; fi; pip install --root-user-action=ignore -r requirements.txt
COPY backend/python .
USER 10001
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
CMD ["python", "-m", "uvicorn", "app.energy.ai_worker:app", "--host", "127.0.0.1", "--port", "18912", "--no-access-log"]
ARG CW_COMMIT=unknown
LABEL org.opencontainers.image.revision=$CW_COMMIT
