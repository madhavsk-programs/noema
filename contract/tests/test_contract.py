import json

import pytest
from pydantic import ValidationError

from noema_contract import EnvelopeAdapter, dump_envelope, parse_envelope
from noema_contract.examples import all_examples
from noema_contract.models import CryDetection, DetectionEnvelope


@pytest.mark.parametrize("name", list(all_examples()))
def test_examples_round_trip(name):
    env = all_examples()[name]
    data = dump_envelope(env)
    again = parse_envelope(json.dumps(data))
    assert again == env


def test_detection_kind_selects_model():
    env = parse_envelope(dump_envelope(all_examples()["detection_cry"]))
    assert isinstance(env, DetectionEnvelope)
    assert isinstance(env.payload, CryDetection)


def test_rejects_unknown_fields_and_naive_time():
    data = dump_envelope(all_examples()["reading"])
    with pytest.raises(ValidationError):
        parse_envelope({**data, "surprise": 1})
    with pytest.raises(ValidationError):
        parse_envelope({**data, "ts": "2026-12-13T14:00:00"})


def test_rejects_out_of_range_fraction():
    data = dump_envelope(all_examples()["reading"])
    data["payload"]["movement"] = 1.5
    with pytest.raises(ValidationError):
        parse_envelope(data)


def test_schema_export_has_every_type():
    schema = json.dumps(EnvelopeAdapter.json_schema())
    for t in ["reading", "detection", "heartbeat", "care_log", "alert", "alert_update", "command"]:
        assert f'"{t}"' in schema
