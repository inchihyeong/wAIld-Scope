import json
from functools import lru_cache

from pydantic import Field
from pydantic_settings import BaseSettings, SettingsConfigDict

IDENTITY_MODES = frozenset({"ENCOUNTER_ONLY", "SHADOW", "REVIEW_ONLY", "AUTO_REID"})


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    app_env: str = "local"
    log_level: str = "INFO"

    clickhouse_host: str = "localhost"
    clickhouse_port: int = 8123
    clickhouse_database: str = "core_ai"
    clickhouse_username: str = "default"
    clickhouse_password: str = ""
    clickhouse_secure: bool = False

    java_gold_delivery_enabled: bool = False
    java_gold_base_url: str | None = None
    java_gold_api_key: str | None = None
    java_gold_timeout_seconds: float = Field(default=30, gt=0)
    java_gold_max_payload_bytes: int = Field(default=10_000_000, ge=1024)

    # Spring detection sink and corrections pull (docs/CORE_AI_SYNC.md). The REST
    # endpoints share java_gold_base_url and java_gold_api_key by contract; the
    # primary detections path is an SQS queue authenticated through IAM.
    detection_sink_enabled: bool = False
    # "sqs" is the contract's primary path (one event per message); "rest" is the
    # manual-backfill fallback and useful for local tests without AWS.
    detection_sink_transport: str = "sqs"
    detection_sqs_queue_url: str | None = None
    detection_sink_poll_seconds: float = Field(default=10, gt=0)
    detection_sink_batch_size: int = Field(default=500, ge=1, le=500)
    spring_corrections_pull_enabled: bool = False
    spring_corrections_page_limit: int = Field(default=500, ge=1, le=2000)

    # Inbound SQS consumption. The image-analysis queue carries S3 ObjectCreated
    # notifications for objects the image collector uploaded; the telemetry queue
    # carries POST /v1/robot-telemetry batch JSON as its message body. Both
    # handlers reuse the idempotent HTTP ingestion paths, so the at-least-once
    # delivery of standard queues is safe.
    sqs_consumer_enabled: bool = False
    image_analysis_queue_url: str | None = None
    telemetry_queue_url: str | None = None
    # 20 is SQS's long-poll maximum: an empty queue costs one request per 20s.
    sqs_consumer_wait_seconds: int = Field(default=20, ge=0, le=20)
    sqs_consumer_max_messages: int = Field(default=10, ge=1, le=10)
    # Must comfortably exceed one batch's worst-case processing time, or a slow
    # batch is redelivered mid-flight and processed twice (harmless but noisy).
    sqs_consumer_visibility_timeout_seconds: int = Field(default=120, ge=0, le=43200)

    # Daily LLM report (docs/Java-내부-API-구현-요청-계약.md section 3). Every number
    # in the report is computed from Gold by code; the LLM writes only the prose
    # sections, so a failed LLM call degrades to a metrics-only report instead of
    # blocking the pipeline.
    daily_report_enabled: bool = False
    # Java push stays off until POST /internal/v1/core-ai/daily-reports exists;
    # generation and ClickHouse storage still run so the history backfills itself.
    daily_report_delivery_enabled: bool = False
    gms_api_key: str | None = None
    gms_openai_base_url: str = "https://gms.ssafy.io/gmsapi/api.openai.com/v1"
    daily_report_llm_model: str = "gpt-5.2"
    daily_report_llm_timeout_seconds: float = Field(default=60, gt=0)
    # Must match dbt's reporting_timezone var: the report reads Gold daily tables
    # whose observed_date is already bucketed in this zone.
    reporting_timezone: str = "Asia/Seoul"

    aws_region: str = "ap-northeast-2"
    s3_bucket: str = "wildlife-core-ai-local"
    presigned_url_ttl_seconds: int = Field(default=300, ge=30, le=3600)

    # S3 ObjectCreated notifications produced by the image collector arrive on
    # this SQS queue. The consumer converts S3 metadata to ObservationInput and
    # reuses the same durable ClickHouse ingestion path as POST /v1/observations.
    input_sqs_queue_url: str | None = None
    input_sqs_wait_time_seconds: int = Field(default=20, ge=1, le=20)
    input_sqs_batch_size: int = Field(default=10, ge=1, le=10)
    input_sqs_error_backoff_seconds: float = Field(default=5, gt=0, le=300)

    inference_provider: str = "mock"
    external_gpu_base_url: str | None = None
    external_gpu_api_key: str | None = None
    external_gpu_timeout_seconds: float = Field(default=30, gt=0)
    worker_poll_seconds: float = Field(default=2, gt=0)
    max_analysis_attempts: int = Field(default=3, ge=1)
    worker_id: str = "core-worker"
    worker_lease_seconds: int = Field(default=300, ge=30)

    # Re-ID vector width is NOT configured here. It is a property of whichever model
    # the GPU service loads (MegaDescriptor-L-384 is 1,536, MiewID is 2,152), and the
    # response states it per vector. Pinning it locally meant every backend change
    # needed a matching edit in two more places, and missing one rejected every
    # request. The invariants that actually protect the gallery are kept instead:
    # a vector must match its own declared dimension, and all frames of an
    # observation must agree on model, dimension and preprocessing.
    #
    # Drift is not silent. Each row stores embedding_model, the gallery is
    # partitioned by it, and /health reports the loaded model. A GPU running an
    # unexpected model yields "no candidates", not wrong matches.
    #
    # Set REID_EXPECTED_MODEL to refuse anything but one model version, for a
    # deployment that wants the drift to be loud instead of merely visible.
    reid_expected_model: str = Field(default="", max_length=128)
    # BioCLIP image features. Stored for later re-scoring but never used to decide an
    # identity: on the dog validation set BioCLIP ranked two different corgis above
    # two photographs of the same corgi.
    bioclip_embedding_dimension: int = Field(default=1024, ge=8)
    # Embeddings produced by different cropping are not comparable, so the gallery is
    # keyed on this alongside the model name.
    embedding_preprocess_version: str = Field(default="raw-rgb-v1", min_length=1, max_length=64)

    # An observation keeps one vector per usable frame instead of collapsing them into
    # a mean vector. A mean over several viewpoints resembles none of them, and the
    # gallery side already scores frame by frame. Similarity is the average of the
    # best REID_TOP_K_FRAMES frame pairs, which beat both the mean vector and a single
    # best pair on the wolf validation set, across three independent models.
    reid_top_k_frames: int = Field(default=3, ge=1, le=50)
    species_confirmation_threshold: float = Field(default=0.80, ge=0, le=1)
    # An absolute floor, unlike the quality weighting inside aggregate_species, which
    # is relative and therefore cancels out when every frame is bad. A frame too
    # blurry to read still draws a confident label: BioCLIP 2.5 called an unusable
    # water deer frame wild_boar at 0.937. Species confidence cannot detect that, so
    # image quality has to be checked on its own. Identifying a species is easier
    # than identifying an individual, so this sits below MIN_EMBEDDING_QUALITY.
    # Calibrate against labelled blurry frames before trusting the default.
    min_species_quality: float = Field(default=0.30, ge=0, le=1)
    # ★ THESE ARE MODEL-SCALE-SPECIFIC. Cosine similarity is not comparable across
    # embedding models, so moving REID_BACKEND without moving these silently breaks
    # identity resolution. The previous 0.85 / 0.65 pair was on BioCLIP's scale
    # (positives averaging 0.899, same-species negatives 0.739) and is above every
    # score MiewID msv3 produced on the leopard cat set - nothing would ever MATCH.
    #
    # Current values are for MegaDescriptor-L-384, from MDV6 crops of that set
    # (2026-08-03, 18 crops / 5 individuals, 41 positive and 112 negative pairs):
    #
    #   positives  min 0.330  p25 0.478  p50 0.534  p75 0.664  max 0.834
    #   negatives                        p50 0.133  p90 0.233  p99 0.279  max 0.361
    #
    # MATCH 0.45 sits 0.089 above the highest same-species negative and still admits
    # 85% of positive pairs. Dropping to 0.40 would admit 98% with zero false matches
    # in this sample, but the calibration guide puts precision first and the sample
    # is small, so the headroom is kept. NEW 0.28 is the negative p99: below it the
    # individual is almost certainly absent from the gallery.
    #
    # MIN_CANDIDATE_MARGIN stays 0.10. MegaDescriptor's negatives sit low (mean
    # 0.138), so a genuine top-1 clears a runner-up by far more than this; the value
    # only bites when two candidates really are indistinguishable.
    #
    # Still provisional: those positives are all same-session, so they overstate
    # what a photograph of the printed panel will score. Re-measure at rehearsal -
    # docs/Re-ID-임계값-보정-가이드.md
    match_similarity_threshold: float = Field(default=0.45, ge=0, le=1)
    new_similarity_threshold: float = Field(default=0.28, ge=0, le=1)
    min_candidate_margin: float = Field(default=0.10, ge=0, le=1)
    min_embedding_quality: float = Field(default=0.60, ge=0, le=1)

    # Tracks from one device that are this close in time are treated as one encounter.
    # Edge trackers split a single animal into several tracks, so an encounter is the
    # unit that carries enough frames to judge a species or an individual.
    #
    # 0 DISABLES POOLING: every track becomes its own encounter. The value only widens
    # the candidate window in assign_encounter, so at 0 the query asks for a track whose
    # first_seen_at is both >= and <= the previous encounter's end, which nothing real
    # satisfies.
    #
    # DEFAULTED TO 0 (2026-08-07). Pooling assumes an encounter holds one animal, and the
    # edge now sends ONE frame per track. That removes the per-event vote entirely, so the
    # encounter decides everything, and with a 120s window a camera pointed at several
    # subjects in a row put them all in one encounter. Measured: 17 events pooled across
    # 149s, 12 rejected by the animal gate and therefore dropped from the vote, and the
    # three surviving dog frames overrode a leopard_cat scored 1.000 - all 17 were written
    # as dog 0.600.
    #
    # What this gives up: pooling was the last correction for a single confidently wrong
    # frame (BioCLIP once read one water deer track as wild_boar 0.937 while seven other
    # frames of the same animal read water_deer above 0.99). With one frame per track that
    # error now reaches the record uncorrected. Accepted because the failure we actually
    # observe is cross-contamination, and because encounter_id keys animal_id: pooling two
    # subjects collapses them into one identity, which is worse and unrecoverable.
    #
    # Arrival gaps are bimodal, so restoring pooling is not delicate: 47 of 56 gaps
    # measured were under 2 seconds and the rest over 60, leaving anything from 5 to 30
    # seconds equivalent. See docs/시연-운영-장애와-복구.md.
    encounter_max_gap_seconds: float = Field(default=0, ge=0)
    # When several encounters are sequentially plausible, the detection box decides
    # which one a track continues: an animal reappears near where it was last seen.
    # Distance is Euclidean in frame-normalized coordinates, so 0.10 is a tenth of the
    # frame. The nearest candidate must beat the runner-up by this much, otherwise the
    # track starts its own encounter rather than guessing. Needs calibration against
    # footage with known individuals.
    encounter_bbox_min_margin: float = Field(default=0.10, ge=0, le=2)

    # How far identity resolution may go per species:
    #   ENCOUNTER_ONLY  no animal_id at all, only encounter grouping
    #   SHADOW          score against the gallery and record it, never merge
    #   REVIEW_ONLY     as SHADOW, plus queue strong candidates for a human
    #   AUTO_REID       merge automatically on threshold
    # SHADOW is the fallback for a species not named below: score and record, never
    # merge. A species we have not thought about must not silently merge identities.
    default_identity_mode: str = "SHADOW"

    # The per-species map lives here rather than in .env because it is a policy, not
    # an environment setting. A database host differs per deployment; whether a badger
    # can be told apart from another badger does not. Keeping it in .env meant every
    # server needed the same hand edit and a stale copy silently disagreed - a server
    # whose .env predates a change keeps the old policy with nothing in the logs to
    # say so. Set SPECIES_IDENTITY_MODES_JSON only to override this deliberately.
    #
    #   AUTO_REID       무늬로 개체가 갈리는 종
    #     삵 leopard_cat 만 실측 근거가 있다 - docs/삵-개체-식별-실측-보고서.md:
    #     개체 5마리 18장에서 분리 AUC 0.9998, 조합 단위 겹침 없음, 임계값 0.45
    #     에서 오매칭 0/112.
    #     반달가슴곰·담비·오소리는 아직 분리도를 측정하지 않았다. 무늬로 갈릴
    #     것이라는 기대에 근거한 승격이므로, 대시보드 개체 수나
    #     gold_reid_separation_daily 가 이상하면 이 세 종부터 SHADOW 로 내린다.
    #     오병합은 원래 다른 개체였다는 사실을 지우므로 되돌릴 수 없다.
    #
    #   ENCOUNTER_ONLY  생김새로 개체가 갈리지 않는 종
    #     갤러리 검색이 노이즈만 돌려주므로 아예 건너뛴다. 개 dog 은 연구 대상이
    #     아니라 개체 추적 자체가 무의미하다.
    species_identity_modes_json: str = (
        '{"leopard_cat":"AUTO_REID",'
        '"asiatic_black_bear":"AUTO_REID",'
        '"yellow_throated_marten":"AUTO_REID",'
        '"badger":"AUTO_REID",'
        '"water_deer":"ENCOUNTER_ONLY",'
        '"roe_deer":"ENCOUNTER_ONLY",'
        '"wild_boar":"ENCOUNTER_ONLY",'
        '"raccoon_dog":"ENCOUNTER_ONLY",'
        '"dog":"ENCOUNTER_ONLY"}'
    )

    # Labels the GPU service scores that are not an animal at all. A win by any of
    # them becomes unknown_animal with NOT_AN_ANIMAL, so a false detection stops
    # inflating the nearest species instead.
    #
    # Must list the same values as the GPU service's BIOCLIP_NON_ANIMAL_LABELS_JSON.
    # Drift is caught by SPECIES_TAXONOMY_VERSION, which both sides compare and which
    # has to be bumped whenever either label list changes.
    non_animal_species_labels_json: str = (
        '["not_animal","rock","tree_branch","leaf_litter","bare_ground","tree_trunk"]'
    )

    # A taxonomy release is part of a model result's meaning. GPU and Core AI
    # must use the same value for a production request.
    species_taxonomy_version: str = Field(default="wildlife-core-v2", min_length=1, max_length=128)
    # Maps an edge-local species code to the canonical Core AI code. The raw edge
    # value remains in Bronze payload; this mapping is used for the operational hint.
    edge_species_mapping_json: str = "{}"

    @property
    def edge_species_mapping(self) -> dict[str, str]:
        try:
            mapping = json.loads(self.edge_species_mapping_json)
        except json.JSONDecodeError as error:
            raise ValueError("EDGE_SPECIES_MAPPING_JSON must be a JSON object") from error
        if not isinstance(mapping, dict):
            raise ValueError("EDGE_SPECIES_MAPPING_JSON must be a JSON object")
        normalized = {str(key).strip(): str(value).strip() for key, value in mapping.items()}
        if any(not key or not value for key, value in normalized.items()):
            raise ValueError("EDGE_SPECIES_MAPPING_JSON keys and values must be non-empty")
        return normalized

    @property
    def non_animal_species(self) -> frozenset[str]:
        try:
            values = json.loads(self.non_animal_species_labels_json)
        except json.JSONDecodeError as error:
            raise ValueError("NON_ANIMAL_SPECIES_LABELS_JSON must be a JSON array") from error
        if not isinstance(values, list):
            raise ValueError("NON_ANIMAL_SPECIES_LABELS_JSON must be a JSON array")
        return frozenset(str(value).strip() for value in values if str(value).strip())

    @property
    def species_identity_modes(self) -> dict[str, str]:
        try:
            mapping = json.loads(self.species_identity_modes_json)
        except json.JSONDecodeError as error:
            raise ValueError("SPECIES_IDENTITY_MODES_JSON must be a JSON object") from error
        if not isinstance(mapping, dict):
            raise ValueError("SPECIES_IDENTITY_MODES_JSON must be a JSON object")
        normalized = {
            str(key).strip(): str(value).strip().upper() for key, value in mapping.items()
        }
        invalid = set(normalized.values()) - IDENTITY_MODES
        if invalid:
            raise ValueError(
                f"unsupported identity modes: {', '.join(sorted(invalid))}. "
                f"Valid values are {', '.join(sorted(IDENTITY_MODES))}"
            )
        return normalized

    def identity_mode_for(self, species: str | None) -> str:
        default = self.default_identity_mode.strip().upper()
        if default not in IDENTITY_MODES:
            raise ValueError(
                f"DEFAULT_IDENTITY_MODE must be one of {', '.join(sorted(IDENTITY_MODES))}"
            )
        if species is None:
            return default
        return self.species_identity_modes.get(species.strip(), default)

    def canonicalize_edge_species(self, species: str | None) -> str | None:
        if species is None:
            return None
        normalized = species.strip()
        return self.edge_species_mapping.get(normalized, normalized)


@lru_cache
def get_settings() -> Settings:
    return Settings()
