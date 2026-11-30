# arrheniq-stats: the statistics engine (ADR 0002). Stateless; needs ARQ_STATS_SECRET (>= 32 bytes) at run time.
# Build:  docker build -t arrheniq-stats stats/
FROM ghcr.io/astral-sh/uv:python3.12-bookworm-slim AS build
WORKDIR /app
ENV UV_COMPILE_BYTECODE=1 UV_LINK_MODE=copy UV_PYTHON_DOWNLOADS=never
COPY pyproject.toml uv.lock README.md ./
RUN uv sync --locked --no-dev --no-install-project
COPY src ./src
RUN uv sync --locked --no-dev

FROM python:3.12-slim-bookworm
RUN useradd --system --uid 10001 --no-create-home stats
WORKDIR /app
COPY --from=build --chown=stats:stats /app /app
ENV PATH="/app/.venv/bin:$PATH" PYTHONUNBUFFERED=1
USER 10001
EXPOSE 8090
HEALTHCHECK --interval=30s --timeout=3s CMD ["python", "-c", "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8090/health')"]
CMD ["uvicorn", "--factory", "arrheniq_stats.app:main", "--host", "0.0.0.0", "--port", "8090", "--no-access-log"]
