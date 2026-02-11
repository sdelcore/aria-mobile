FROM python:3.12-slim

WORKDIR /app

# Install system dependencies
RUN apt-get update && apt-get install -y --no-install-recommends \
    gcc \
    && rm -rf /var/lib/apt/lists/*

# Copy project files
COPY pyproject.toml .
COPY src/ src/

# Install Python dependencies
RUN pip install --no-cache-dir .

# Create non-root user
RUN useradd -m -u 1000 ariatap
USER ariatap

# Expose port
EXPOSE 8000

# Run server
CMD ["python", "-m", "uvicorn", "ariatap.main:app", "--host", "0.0.0.0", "--port", "8000"]
