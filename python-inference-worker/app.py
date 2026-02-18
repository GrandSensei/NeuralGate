from fastapi import FastAPI
from pydantic import BaseModel
from transformers import pipeline
from contextlib import asynccontextmanager
import os

# Global variable to hold our AI model in memory
nlp_model = None


# Modern FastAPI lifespan manager to load the model on startup
@asynccontextmanager
async def lifespan(app: FastAPI):
    global nlp_model
    print("Loading AI model into memory... this might take a few seconds.")
    nlp_model = pipeline("sentiment-analysis", model="distilbert-base-uncased-finetuned-sst-2-english")
    print("Model loaded successfully!")
    yield
    # Any shutdown cleanup code would go here


app = FastAPI(title="NeuralGate Inference Worker", lifespan=lifespan)


class InferenceRequest(BaseModel):
    text: str


@app.post("/predict")
def predict(request: InferenceRequest):
    result = nlp_model(request.text)[0]
    pod_name = os.getenv("HOSTNAME", "unknown-pod")

    return {
        "text": request.text,
        "prediction": result["label"],
        "confidence": round(result["score"], 4),
        "processed_by": pod_name
    }


if __name__ == "__main__":
    import uvicorn

    uvicorn.run(app, host="0.0.0.0", port=5000)