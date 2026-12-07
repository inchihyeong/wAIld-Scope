import asyncio
import logging
import secrets
from contextlib import asynccontextmanager
from typing import Annotated

from fastapi import Depends, FastAPI, Header, HTTPException, Request, status

from app.config import get_settings
from app.image_loader import ImageDownloadError
from app.model_runner import InferenceEngine, ModelLoadError
from app.schemas import HealthResponse, ObservationInferenceRequest, ObservationInferenceResponse

settings = get_settings()
logging.basicConfig(level=settings.log_level)
logger = logging.getLogger(__name__)


@asynccontextmanager
async def lifespan(app: FastAPI):
    engine = InferenceEngine(settings)
    app.state.inference_engine = engine
    if settings.model_warmup_on_start:
        await asyncio.to_thread(engine.warmup)
    yield


app = FastAPI(
    title="Wildlife GPU Inference",
    version="0.1.0",
    description="Stateless BioCLIP species classification and MiewID embedding service.",
    lifespan=lifespan,
)


def get_engine(request: Request) -> InferenceEngine:
    return request.app.state.inference_engine


async def require_api_key(
    authorization: Annotated[str | None, Header()] = None,
) -> None:
    if not settings.gpu_api_key:
        return
    expected = f"Bearer {settings.gpu_api_key}"
    if authorization is None or not secrets.compare_digest(authorization, expected):
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="invalid GPU API key")


@app.get("/health", response_model=HealthResponse)
async def health(engine: InferenceEngine = Depends(get_engine)) -> HealthResponse:
    try:
        import torch

        cuda_available = torch.cuda.is_available()
    except ImportError:
        cuda_available = False
    current_status = "ready" if engine.ready else "failed" if engine.load_error else "not_loaded"
    return HealthResponse(
        status=current_status,
        model_mode=settings.model_mode,
        device=engine.device,
        cuda_available=cuda_available,
        embedding_dimension=settings.gpu_reid_embedding_dimension,
        species_model_version=settings.bioclip_model_version,
        reid_model_version=settings.reid_model_version,
        species_taxonomy_version=settings.species_taxonomy_version,
        bioclip_embedding_enabled=settings.bioclip_embedding_enabled,
        bioclip_embedding_dimension=settings.gpu_bioclip_embedding_dimension,
        embedding_preprocess_version=settings.embedding_preprocess_version,
        detail=engine.load_error,
    )


@app.post("/v1/models/warmup", dependencies=[Depends(require_api_key)])
async def warmup_models(engine: InferenceEngine = Depends(get_engine)) -> HealthResponse:
    try:
        await asyncio.to_thread(engine.warmup)
    except ModelLoadError as error:
        logger.exception("GPU model warmup failed")
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=str(error)
        ) from error
    return await health(engine)


@app.post(
    "/v1/infer/observation",
    response_model=ObservationInferenceResponse,
    dependencies=[Depends(require_api_key)],
)
async def infer_observation(
    payload: ObservationInferenceRequest,
    engine: InferenceEngine = Depends(get_engine),
) -> ObservationInferenceResponse:
    try:
        return await asyncio.to_thread(engine.infer, payload)
    except ImageDownloadError as error:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail=str(error)
        ) from error
    except (ModelLoadError, ValueError) as error:
        logger.exception("GPU inference failed for event %s", payload.event_id)
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=str(error)
        ) from error
