#!/usr/bin/env python3
"""Upload a release APK as a draft version to RuStore using Public API v1."""

import base64
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone

BASE_URL = "https://public-api.rustore.ru"


def normalize_pem(raw_key: str) -> str:
    key = raw_key.strip()
    if "BEGIN " in key:
        return key + "\n"
    compact = "".join(key.split())
    lines = [compact[i : i + 64] for i in range(0, len(compact), 64)]
    return "-----BEGIN PRIVATE KEY-----\n" + "\n".join(lines) + "\n-----END PRIVATE KEY-----\n"


def sign_with_openssl(message: str, pem_key: str) -> str:
    with tempfile.NamedTemporaryFile("w", suffix=".pem", delete=False) as tf:
        tf.write(pem_key)
        pem_path = tf.name
    try:
        proc = subprocess.run(
            ["openssl", "dgst", "-sha512", "-sign", pem_path],
            input=message.encode("utf-8"),
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            check=True,
        )
        return base64.b64encode(proc.stdout).decode("ascii")
    finally:
        if os.path.exists(pem_path):
            os.remove(pem_path)


def api_json(method: str, path: str, body: dict | None = None, token: str | None = None) -> dict:
    url = f"{BASE_URL}{path}"
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Public-Token"] = token

    for attempt in range(4):
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=60) as resp:
                return json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as e:
            err_body = e.read().decode("utf-8", errors="replace")
            is_moderation_limit = (
                e.code == 429 and ("модерац" in err_body.lower() or "лимит" in err_body.lower())
            )
            if e.code == 429 and not is_moderation_limit and attempt < 3:
                retry_after = e.headers.get("Retry-After")
                default_waits = [15, 35, 65]
                wait_sec = default_waits[attempt]
                if retry_after and retry_after.strip().isdigit():
                    wait_sec = max(wait_sec, min(int(retry_after.strip()) + 2, 120))
                print(
                    f"HTTP 429 on {method} {path} (Retry-After={retry_after}, body={err_body}); "
                    f"retrying in {wait_sec}s..."
                )
                time.sleep(wait_sec)
                continue
            raise RuntimeError(f"HTTP {e.code} on {method} {path}: {err_body}") from e
    raise RuntimeError(f"Exhausted retries on {method} {path}")


def main() -> int:
    key_id = os.environ.get("RUSTORE_KEY_ID", "").strip()
    private_key_raw = os.environ.get("RUSTORE_PRIVATE_KEY", "").strip()
    package_name = os.environ.get("RUSTORE_PACKAGE_NAME", "").strip()
    apk_path = os.environ.get("RUSTORE_APK_PATH", "").strip()
    whats_new_file = os.environ.get("RUSTORE_WHATS_NEW_FILE", "").strip()
    publish_commit = os.environ.get("RUSTORE_PUBLISH", "false").strip().lower() == "true"

    if not key_id or not private_key_raw:
        print("RUSTORE_KEY_ID or RUSTORE_PRIVATE_KEY is missing; skipping RuStore upload.")
        return 0
    if not package_name or not os.path.isfile(apk_path):
        print(f"Missing packageName ('{package_name}') or APK ('{apk_path}')", file=sys.stderr)
        return 1

    whats_new = ""
    if whats_new_file and os.path.isfile(whats_new_file):
        with open(whats_new_file, "r", encoding="utf-8") as f:
            whats_new = f.read().strip()[:500]
    if not whats_new:
        whats_new = "Исправления ошибок и повышение стабильности."

    # 1. Authenticate and obtain JWE Public-Token
    timestamp = datetime.now(timezone.utc).isoformat(timespec="milliseconds")
    signature = sign_with_openssl(f"{key_id}{timestamp}", normalize_pem(private_key_raw))
    auth_resp = api_json(
        "POST",
        "/public/auth",
        {"keyId": key_id, "timestamp": timestamp, "signature": signature},
    )
    if auth_resp.get("code") != "OK":
        raise RuntimeError(f"RuStore auth failed: {auth_resp}")
    token = auth_resp["body"]["jwe"]
    print("RuStore auth succeeded.")

    # 2. Create draft version (inherits existing store metadata), or reuse existing draft if one already exists
    time.sleep(2)
    try:
        draft_resp = api_json(
            "POST",
            f"/public/v1/application/{package_name}/version",
            {"whatsNew": whats_new},
            token=token,
        )
        if draft_resp.get("code") != "OK":
            raise RuntimeError(f"RuStore draft creation failed: {draft_resp}")
        version_id = draft_resp["body"]
        print(f"Created RuStore draft versionId={version_id}")
    except Exception as create_err:
        print(f"Draft creation returned error ({create_err}); checking for existing DRAFT...")
        list_resp = api_json(
            "GET",
            f"/public/v1/application/{package_name}/version?versionStatuses=DRAFT",
            token=token,
        )
        content = (list_resp.get("body") or {}).get("content") or []
        if not content:
            raise create_err
        version_id = content[0]["versionId"]
        print(f"Reusing existing RuStore draft versionId={version_id}")

    # 3. Upload APK to draft
    time.sleep(2)
    upload_url = (
        f"{BASE_URL}/public/v1/application/{package_name}/version/{version_id}/apk"
        "?servicesType=Unknown&isMainApk=true"
    )
    upload_proc = subprocess.run(
        [
            "curl",
            "-sS",
            "-w",
            "\n%{http_code}",
            "-X",
            "POST",
            "-H",
            f"Public-Token: {token}",
            "-F",
            f"file=@{apk_path}",
            upload_url,
        ],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        check=True,
    )
    out_lines = upload_proc.stdout.strip().rsplit("\n", 1)
    resp_text = out_lines[0] if out_lines else ""
    http_code = out_lines[1] if len(out_lines) > 1 else ""
    if http_code != "200":
        raise RuntimeError(f"RuStore APK upload failed (HTTP {http_code}): {resp_text}")
    upload_json = json.loads(resp_text)
    if upload_json.get("code") != "OK":
        raise RuntimeError(f"RuStore APK upload error: {upload_json}")
    print(f"Uploaded APK to RuStore draft versionId={version_id}")

    # 4. Optional commit to moderation
    if publish_commit:
        time.sleep(3)
        try:
            commit_resp = api_json(
                "POST",
                f"/public/v1/application/{package_name}/version/{version_id}/commit?priorityUpdate=0",
                body=None,
                token=token,
            )
            if commit_resp.get("code") != "OK":
                raise RuntimeError(f"RuStore commit failed: {commit_resp}")
            print(f"Submitted RuStore versionId={version_id} to moderation.")
        except RuntimeError as commit_err:
            msg = str(commit_err)
            if "HTTP 429" in msg and ("модерац" in msg.lower() or "лимит" in msg.lower()):
                print(
                    f"::warning::RuStore draft versionId={version_id} with APK is uploaded, "
                    "but /commit was skipped because another app/version is currently in moderation. "
                    "Re-run this workflow once current moderation completes."
                )
                return 0
            raise
    else:
        print(f"Left RuStore versionId={version_id} as DRAFT (RUSTORE_PUBLISH=false).")

    return 0


if __name__ == "__main__":
    sys.exit(main())
