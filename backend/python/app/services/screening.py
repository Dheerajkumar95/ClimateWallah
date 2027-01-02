"""Advisory file checks. No file contents are sent to a model."""
from hashlib import sha256


def inspect_file(name, content):
    ext = name.rsplit(".", 1)[-1].lower()
    magic = {"pdf": b"%PDF-", "jpg": b"\xff\xd8\xff", "jpeg": b"\xff\xd8\xff",
             "png": b"\x89PNG\r\n\x1a\n", "docx": b"PK\x03\x04", "xlsx": b"PK\x03\x04",
             "webp": b"RIFF"}
    flags = []
    if not content.strip():
        flags.append("Empty document")
    if ext not in magic:
        flags.append("Format needs manual review")
    elif not content.startswith(magic[ext]) or (ext == "webp" and content[8:12] != b"WEBP"):
        flags.append("Check the file format")
    elif ext == "pdf":
        if b"%%EOF" not in content[-4096:]:
            flags.append("PDF may be incomplete")
        if b"/Encrypt" in content:
            flags.append("Check PDF access restrictions")
    return {"digest": sha256(content).hexdigest(), "flags": flags}
