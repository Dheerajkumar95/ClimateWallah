"""Rebuild or compare the Java form-schema resource against the Python source."""
import argparse
import base64
import gzip
import json
import re
from datetime import date
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "backend/python/app/energy"))
from form_schema import get_schema

target = ROOT / "backend/java/energy-service/src/main/resources/energy-schema.gz.b64"
parser = argparse.ArgumentParser()
parser.add_argument("--write", action="store_true")
args = parser.parse_args()
schema = get_schema()
if args.write:
    raw = json.dumps(schema, ensure_ascii=False, separators=(",", ":")).encode()
    target.write_bytes(base64.encodebytes(gzip.compress(raw, mtime=0)))
# EnergySchema.java moves the latest allowed year forward in the same way when the service starts.
stored = re.sub(r'("min":1800,"max":)\d{4}', rf"\g<1>{date.today().year + 10}", gzip.decompress(base64.decodebytes(target.read_bytes())).decode())
if json.loads(stored) != schema:
    raise SystemExit("Schema mismatch. Review the workbook and regenerate with --write")
print("Matched", len(schema["sections"]), "energy sections")
