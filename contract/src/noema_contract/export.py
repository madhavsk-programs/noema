"""Write the contract as JSON Schema + example JSON files, for the Kotlin, Dart and TypeScript apps.

Run:  uv run noema-export-contract
"""

from __future__ import annotations

import json
from pathlib import Path

from .examples import all_examples
from .models import EnvelopeAdapter

CONTRACT_DIR = Path(__file__).resolve().parents[2]


def main() -> None:
    schema_dir = CONTRACT_DIR / "schema"
    examples_dir = CONTRACT_DIR / "examples"
    schema_dir.mkdir(exist_ok=True)
    examples_dir.mkdir(exist_ok=True)

    schema = EnvelopeAdapter.json_schema()
    schema["$schema"] = "https://json-schema.org/draft/2020-12/schema"
    schema["title"] = "NOEMA Envelope v1"
    (schema_dir / "envelope.schema.json").write_text(json.dumps(schema, indent=2) + "\n", encoding="utf-8")

    for name, env in all_examples().items():
        (examples_dir / f"{name}.json").write_text(
            json.dumps(env.model_dump(mode="json"), indent=2) + "\n", encoding="utf-8"
        )
    print(f"Wrote {schema_dir / 'envelope.schema.json'} and {len(all_examples())} examples to {examples_dir}")


if __name__ == "__main__":
    main()
