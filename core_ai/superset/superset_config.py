import os


SECRET_KEY = os.environ["SUPERSET_SECRET_KEY"]
SQLALCHEMY_DATABASE_URI = (
    "sqlite:////app/superset_home/superset.db?check_same_thread=false"
)

ROW_LIMIT = 10000
WTF_CSRF_ENABLED = True
TALISMAN_ENABLED = False

CACHE_CONFIG = {
    "CACHE_TYPE": "SimpleCache",
    "CACHE_DEFAULT_TIMEOUT": 300,
}
DATA_CACHE_CONFIG = {
    "CACHE_TYPE": "SimpleCache",
    "CACHE_DEFAULT_TIMEOUT": 300,
}

FEATURE_FLAGS = {
    "EMBEDDED_SUPERSET": True,
}
