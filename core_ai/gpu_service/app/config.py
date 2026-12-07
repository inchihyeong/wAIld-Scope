import json
from functools import lru_cache

from pydantic import Field, field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

# Output width of each Re-ID backend. Kept beside the backend choice rather than
# exposed as a setting: it is a property of the model, and a knob that can disagree
# with the model it describes is only ever a way to break a deployment.
REID_EMBEDDING_DIMENSIONS = {"megadescriptor": 1536, "miewid": 2152}


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    app_env: str = "local"
    log_level: str = "INFO"

    gpu_device: str = "cuda"
    gpu_require_cuda: bool = True
    model_mode: str = "real"  # real | mock
    model_warmup_on_start: bool = True
    gpu_api_key: str | None = None

    allowed_url_host_suffixes: str = "amazonaws.com"
    download_timeout_seconds: float = Field(default=20, gt=0, le=120)
    max_download_bytes: int = Field(default=12 * 1024 * 1024, ge=1_024)
    max_image_pixels: int = Field(default=40_000_000, ge=1_000_000)
    max_images_per_request: int = Field(default=5, ge=1, le=20)

    # BioCLIP 2.5 Huge is loaded explicitly through pybioclip so
    # inference responses can always be traced to a reproducible model release.
    bioclip_model_id: str = "hf-hub:imageomics/bioclip-2.5-vith14"
    bioclip_model_version: str = "imageomics/bioclip-2.5-vith14"
    species_taxonomy_version: str = Field(default="wildlife-core-v2", min_length=1, max_length=128)
    bioclip_species_labels_json: str = (
        '["dog","asiatic_black_bear","wild_boar","water_deer","roe_deer",'
        '"raccoon_dog","leopard_cat","badger","yellow_throated_marten"]'
    )

    # Labels for things that are not an animal, so a false detection has somewhere for
    # its probability to go. BioCLIP scores a softmax over the candidate set: with
    # animals alone the argmax of a rock photo is necessarily some animal.
    #
    # MEASURED, and the honest result is that this helps only sometimes
    # (2026-08-05, background crops cut from the leopard cat photos):
    #
    #   snow field   leopard cat 0.66  ->  bare ground 0.99   caught
    #   leaf litter  marten 1.00       ->  marten 1.00        no change
    #   forest       roe deer 0.96     ->  roe deer 0.96      no change
    #   rock/mud     water deer 0.43   ->  water deer 0.43    no change
    #
    # BioCLIP's text encoder is trained on taxonomic names, so it reads every label as
    # "which organism is this" - a non-taxonomic label lands out of distribution and
    # loses to whichever animal the texture resembles. Plant labels (moss, fern, grass,
    # dead leaves) were tried on the same crops and scored identically, so this is not
    # a wording problem. "Not an animal" is a concept the model cannot represent.
    #
    # It stays because it costs nothing and does catch the colour-distinct cases: real
    # leopard cat crops all held leopard_cat at 1.00 with these labels present. But the
    # actual filter is the edge detector, not this. See docs/오탐-필터-실측.md.
    #
    # snake_case like the species labels: the classifier turns underscores into spaces
    # for the text encoder, so the canonical value that reaches Core AI stays in the
    # same vocabulary style as a species code.
    bioclip_non_animal_labels_json: str = (
        '["rock","tree_branch","leaf_litter","bare_ground","tree_trunk"]'
    )

    # A general CLIP run before the species classifier, purely to answer "is this an
    # animal at all". BioCLIP cannot: it scores a softmax over a candidate set and its
    # text encoder is trained on taxonomic names, so every label is read as "which
    # organism is this" and a non-animal has nowhere to go.
    #
    # MEASURED on the false detections that actually reached the dashboard
    # (2026-08-06). BioCLIP's own answer is in the middle column:
    #
    #   test_2  사원증(printed person)  asiatic_black_bear 0.95   gate 0.0002
    #   test3   망에 담긴 물건           yellow_throated..  0.94   gate 0.029
    #   test4   잔디                    rock               0.83   gate 0.003
    #   test_1  빈 면                   water_deer         0.78   gate 0.004
    #   삵 crop 6장                     leopard_cat        1.00   gate 0.989-1.000
    #
    # Three of the four cleared SPECIES_CONFIRMATION_THRESHOLD, so they were being
    # recorded as CONFIRMED observations of endangered species.
    #
    # THRESHOLD RAISED 0.5 -> 0.85 (2026-08-07). The first false detection to get
    # through the gate was a black sandal crop scoring 0.7621 - 16x higher than any
    # previously measured reject. (Sample lives at test_images/wrong/, which is
    # gitignored, so it is not in the repo.) Prompt work alone does
    # not fix it: adding eight object-specific reject prompts only moves it to 0.5452,
    # still above 0.5. Raising the threshold does, and it is nearly free on recall
    # because real animals sit far away from it:
    #
    #   신발 crop (the penetrator)        0.7621  -> rejected at 0.85
    #   슬라이드                           0.0459  -> rejected
    #   삵 crop 18장                      0.9886-0.9999  -> all kept
    #   늑대 crop 9장                     0.9859-0.9991  -> all kept
    #   종별 전체사진 5장                   0.9992-0.9999  -> all kept
    #
    # All 32 positives (5+ species, both crop and full-frame) score >= 0.9844, so
    # 0.55-0.98 is empty space. Margins at 0.85: 0.136 on the positive side, 0.088 on
    # the negative side.
    #
    # PROVISIONAL - only one hard negative. Known rejects are 0.0002 / 0.0026 / 0.0042
    # / 0.0290 / 0.0459 / 0.7621, so the next penetrator could land above 0.85. Tuning
    # a threshold to a single sample is what went wrong on 2026-08-05. Re-derive this
    # once test_images/wrong/ holds 10-20 samples, and decide on the prompt additions
    # then (they widen the margin to 0.30). Full measurement: docs/오탐-필터-실측.md 9장.
    #
    # ViT-B-32 is ~600MB and under 1GB of VRAM - the smallest model in the service -
    # and open_clip is already a pybioclip dependency, so nothing new is installed.
    animal_gate_enabled: bool = True
    animal_gate_model: str = "ViT-B-32"
    animal_gate_pretrained: str = "laion2b_s34b_b79k"
    animal_gate_threshold: float = Field(default=0.85, ge=0, le=1)

    # The verdict is the SUMMED probability of the animal prompts, not the single
    # best label. On the measured rejects the top label was usually "a blurry photo
    # of nothing in particular" - no individual prompt describes them well, but every
    # animal prompt scores low, and that is the signal.
    animal_gate_animal_prompts_json: str = (
        '["a photo of an animal","a wild animal in nature","a mammal","a bird"]'
    )
    animal_gate_reject_prompts_json: str = (
        '["a photo of an object","a photo of a plant","a photo of the ground",'
        '"a photo of a man-made object","a photo of a printed image or screen",'
        '"a blurry photo of nothing in particular","a photo of a person"]'
    )
    # Reported as the winning species when the gate rejects. Core AI lists this in
    # NON_ANIMAL_SPECIES_LABELS_JSON, so its existing handling takes over:
    # unknown_animal + NOT_AN_ANIMAL, and detection_sink withholds it.
    animal_gate_reject_label: str = "not_animal"

    # BioCLIP image features are produced by the same forward pass that yields the
    # species probabilities, so returning them costs no extra GPU time. Disable this
    # only to shrink the response payload during a staged rollout.
    bioclip_embedding_enabled: bool = True
    gpu_bioclip_embedding_dimension: int = Field(default=1024, ge=8)

    # Identifies how the image was prepared before the model transform. Bump this
    # whenever cropping or letterbox removal changes, because embeddings produced by
    # different preprocessing are not comparable.
    embedding_preprocess_version: str = Field(default="raw-rgb-v1", min_length=1, max_length=64)

    # Which Re-ID embedder to load. The gallery is partitioned by embedding_model,
    # so switching this does not corrupt stored vectors - it makes the other
    # backend's vectors unreachable until it is switched back. Both stay loadable
    # on purpose: MegaDescriptor is CC BY-NC-4.0, so a commercial requirement would
    # force a return to miewid, and that must not need a code change.
    #
    # megadescriptor wins clearly on MDV6 crops of the leopard cat set (2026-08-03,
    # 18 crops / 5 individuals). At the lowest threshold with zero false matches it
    # keeps 98% of same-individual pairs, against 73% for miewid msv3:
    #
    #                   gap     AUC      margin   thr(FM=0)  pos kept
    #   megadescriptor  0.430   0.9998   -0.031   0.361      98%
    #   miewid3         0.251   0.9776   -0.148   0.434      73%
    #
    # Cost: 195M params vs 51M, 3.1GB VRAM vs 0.9GB, 99ms vs 28ms per image.
    # Irrelevant at demo scale (two observations, <=5 frames each).
    #
    # NOT YET VALIDATED: every positive pair in that run is same-session, so
    # scene_confound_auc could not be computed. Re-measure on photographs of the
    # printed panel before trusting the ranking. See docs/임베딩-모델-벤치마크.md.
    reid_backend: str = "megadescriptor"

    miewid_model_id: str = "conservationxlabs/miewid-msv3"
    miewid_model_revision: str = "main"
    miewid_model_version: str = "conservationxlabs/miewid-msv3"

    # timm model id, so it needs the hf-hub: prefix. L-384 ships safetensors and
    # loads cleanly; BVRA's 2025 variants (DINOv2-518, CLIP-336, T-CNN-288) ship a
    # pickled .bin that timm mis-loads - see poc/benchmark_embedding_models.py.
    megadescriptor_model_id: str = "hf-hub:BVRA/MegaDescriptor-L-384"
    megadescriptor_model_version: str = "BVRA/MegaDescriptor-L-384"

    # Derived from the backend, not configured. GPU_REID_EMBEDDING_DIMENSION left in
    # an existing .env is ignored rather than obeyed, so switching backends needs no
    # env edit and cannot half-apply.
    @property
    def gpu_reid_embedding_dimension(self) -> int:
        return REID_EMBEDDING_DIMENSIONS[self.reid_backend]

    @property
    def reid_model_version(self) -> str:
        """Version string stored with every vector, so a gallery never mixes models."""
        if self.reid_backend == "miewid":
            return self.miewid_model_version
        return self.megadescriptor_model_version

    @field_validator("reid_backend")
    @classmethod
    def validate_reid_backend(cls, value: str) -> str:
        normalized = value.lower().strip()
        if normalized not in {"miewid", "megadescriptor"}:
            raise ValueError("REID_BACKEND must be 'miewid' or 'megadescriptor'")
        return normalized

    @field_validator("model_mode")
    @classmethod
    def validate_model_mode(cls, value: str) -> str:
        normalized = value.lower().strip()
        if normalized not in {"real", "mock"}:
            raise ValueError("MODEL_MODE must be 'real' or 'mock'")
        return normalized

    @property
    def allowed_host_suffixes(self) -> tuple[str, ...]:
        return tuple(
            part.strip().lower().lstrip(".")
            for part in self.allowed_url_host_suffixes.split(",")
            if part.strip()
        )

    @staticmethod
    def _parse_labels(raw: str, env_name: str, *, allow_empty: bool = False) -> tuple[str, ...]:
        try:
            values = json.loads(raw)
        except json.JSONDecodeError as error:
            raise ValueError(f"{env_name} must be a JSON string array") from error
        if not isinstance(values, list) or (not values and not allow_empty):
            raise ValueError(f"{env_name} must contain at least one label")
        labels = tuple(str(value).strip() for value in values)
        if any(not label or len(label) > 100 for label in labels):
            raise ValueError(f"{env_name} labels must be non-empty strings up to 100 characters")
        if len(set(labels)) != len(labels):
            raise ValueError(f"{env_name} labels must be unique")
        return labels

    @property
    def species_labels(self) -> tuple[str, ...]:
        return self._parse_labels(
            self.bioclip_species_labels_json, "BIOCLIP_SPECIES_LABELS_JSON"
        )

    @property
    def non_animal_labels(self) -> tuple[str, ...]:
        """May be empty, which restores the animals-only behaviour."""
        return self._parse_labels(
            self.bioclip_non_animal_labels_json,
            "BIOCLIP_NON_ANIMAL_LABELS_JSON",
            allow_empty=True,
        )

    @property
    def animal_gate_animal_prompts(self) -> tuple[str, ...]:
        return self._parse_labels(
            self.animal_gate_animal_prompts_json, "ANIMAL_GATE_ANIMAL_PROMPTS_JSON"
        )

    @property
    def animal_gate_reject_prompts(self) -> tuple[str, ...]:
        return self._parse_labels(
            self.animal_gate_reject_prompts_json, "ANIMAL_GATE_REJECT_PROMPTS_JSON"
        )

    @property
    def classifier_labels(self) -> tuple[str, ...]:
        """What BioCLIP actually scores: species first, then the non-animal labels.

        Species stay at the front so an index into the species part means the same
        thing whether or not non-animal labels are configured.
        """
        labels = self.species_labels + self.non_animal_labels
        if len(set(labels)) != len(labels):
            raise ValueError(
                "BIOCLIP_NON_ANIMAL_LABELS_JSON overlaps BIOCLIP_SPECIES_LABELS_JSON"
            )
        return labels


@lru_cache
def get_settings() -> Settings:
    return Settings()
