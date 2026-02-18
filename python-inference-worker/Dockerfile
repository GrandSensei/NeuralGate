# Start with a slim Python image
FROM python:3.9-slim

WORKDIR /app

# 1. Install the system library PyTorch needs for CPU math on arm64
RUN apt-get update && apt-get install -y libgomp1 && rm -rf /var/lib/apt/lists/*

# Install the Python dependencies first (Docker caches this step to save time later)
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

# --- THE KUBERNETES OPTIMIZATION ---
# Download the AI model directly into the Docker image so pods start instantly
RUN python -c "from transformers import pipeline; pipeline('sentiment-analysis', model='distilbert-base-uncased-finetuned-sst-2-english')"

# Copy the actual application code
COPY app.py .

# Expose port 5000
EXPOSE 5000

# Start the FastAPI server
CMD ["python", "app.py"]