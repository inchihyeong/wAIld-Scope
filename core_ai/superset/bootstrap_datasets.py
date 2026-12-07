"""Register the ClickHouse Gold tables as idempotent Superset datasets."""

from superset.app import create_app


DATABASE_NAME = "Core AI Gold"
SCHEMA_NAME = "core_ai"
GOLD_TABLES = (
    "gold_daily_species_metrics",
    "gold_daily_species_regions",
)


def main() -> None:
    app = create_app()

    with app.app_context():
        from superset import db
        from superset.connectors.sqla.models import SqlaTable
        from superset.models.core import Database

        database = (
            db.session.query(Database)
            .filter(Database.database_name == DATABASE_NAME)
            .one()
        )

        for table_name in GOLD_TABLES:
            dataset = (
                db.session.query(SqlaTable)
                .filter(
                    SqlaTable.database_id == database.id,
                    SqlaTable.schema == SCHEMA_NAME,
                    SqlaTable.table_name == table_name,
                )
                .one_or_none()
            )

            if dataset is None:
                dataset = SqlaTable(
                    database=database,
                    schema=SCHEMA_NAME,
                    table_name=table_name,
                )

            metadata = dataset.fetch_metadata()
            db.session.commit()
            print(
                f"dataset={SCHEMA_NAME}.{table_name} "
                f"added={len(metadata.added)} "
                f"removed={len(metadata.removed)} "
                f"modified={len(metadata.modified)}"
            )


if __name__ == "__main__":
    main()
