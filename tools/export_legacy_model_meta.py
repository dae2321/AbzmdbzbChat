#!/usr/bin/env python3
"""从旧版 Python 网关导出逐模型能力元数据，供新版 Kotlin 网关读取。

旧网关的 /v1/models 会把 context_length、max_output_tokens、思考档位/开关形态
补齐到每个模型；这些事实分散在旧网关的文档快照、静态表、PostgreSQL 学习表中。
本脚本只读复用旧网关代码计算一次，输出精简 JSON：

    {"generatedAt": "...", "models": {"<id>": {"contextLength": ..., "maxOutputTokens": ..., "reasoning": {...}}}}

在新版网关数据目录运行：
    ABZ_LEGACY_DIR=~/Desktop/Abzmdbzb_Api/Abzmdbzb \
      python3 export_legacy_model_meta.py --out ~/.abzmdbzb-gateway/model_meta.json
需要在旧网关的 Python 虚拟环境中执行（依赖 psycopg2/dotenv 与 app 包）。
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
import urllib.request
from datetime import datetime, timezone
from pathlib import Path


def fetch_active_ids(public_url: str) -> list[str]:
    try:
        with urllib.request.urlopen(public_url.rstrip("/") + "/api/models", timeout=8) as r:
            data = json.loads(r.read().decode("utf-8"))
        return [m["id"] for m in data.get("models", []) if m.get("id") and m["id"] != "auto"]
    except Exception as e:
        print(f"[warn] 读取 {public_url}/api/models 失败：{e}", file=sys.stderr)
        return []


def load_db_ids() -> list[str]:
    from app.database import get_connection  # type: ignore

    conn = get_connection()
    try:
        cur = conn.cursor()
        cur.execute("select model_id from model_overrides union select model_id from model_capabilities union select model_id from model_snapshots where status <> 'removed'")
        return sorted({r[0] for r in cur.fetchall() if r[0]})
    finally:
        conn.close()


def load_db_meta() -> tuple[dict, dict]:
    import psycopg2

    conn = psycopg2.connect(
        host=os.getenv("PG_GATEWAY_HOST", "127.0.0.1"),
        port=int(os.getenv("PG_GATEWAY_PORT", "5432")),
        dbname=os.getenv("PG_GATEWAY_DB"),
        user=os.getenv("PG_GATEWAY_USER"),
        password=os.getenv("PG_GATEWAY_PASSWORD"),
    )
    try:
        cur = conn.cursor()
        cur.execute("select model_id, context_length, max_output_tokens from model_overrides")
        overrides = {r[0]: {"context_length": r[1], "max_output_tokens": r[2]} for r in cur.fetchall()}
        cur.execute("select model_id, context_length, max_output_tokens from model_capabilities")
        caps = {r[0]: {"context_length": r[1], "max_output_tokens": r[2]} for r in cur.fetchall()}
        return overrides, caps
    finally:
        conn.close()


_TIER_ORDER = ["minimal", "low", "medium", "high", "xhigh", "max"]


def _lowest_tier(tiers: list[str]) -> str:
    ordered = [t for t in _TIER_ORDER if t in tiers]
    if ordered:
        return ordered[0]
    non_none = [t for t in tiers if t != "none"]
    return non_none[0] if non_none else ""


def normalize_reasoning(spec: dict | None) -> dict:
    if not isinstance(spec, dict):
        return {
            "supported": False,
            "style": "none",
            "field": "",
            "tiers": [],
            "canDisable": False,
            "disableMode": "",
            "offTier": "",
            "switchField": "",
            "budgetField": "",
            "budgetMax": 0,
            "note": "该模型上游未提供思考控制参数",
        }
    tiers = [str(t).lower() for t in (spec.get("tiers") or []) if str(t).strip()]
    switch = str(spec.get("switch") or "")
    location = str(spec.get("location") or "top")
    omitted = spec.get("omitted")
    off_value = spec.get("off_value")
    budget = spec.get("budget") if isinstance(spec.get("budget"), dict) else {}
    budget_field = str(budget.get("field") or "")
    budget_max = int(budget.get("max") or 0)
    notes = [str(n) for n in (spec.get("notes") or []) if n]

    if tiers and location == "top":
        style = "top_enum"
        field = str(spec.get("param") or "reasoning_effort")
        if "none" in tiers:
            can_disable, disable_mode = True, "tier_none"
        elif switch and off_value is False:
            can_disable, disable_mode = True, "switch"
        else:
            can_disable, disable_mode = False, ""
        off_tier = _lowest_tier(tiers)
    elif switch or location == "ctk":
        style = "switch"
        field = switch or str(spec.get("param") or "enable_thinking")
        tiers = []
        can_disable = not (omitted == "still_thinks" or off_value is None)
        disable_mode = "switch" if can_disable else ""
        off_tier = ""
    elif omitted == "still_thinks":
        style = "always"
        field = ""
        tiers = []
        can_disable = False
        disable_mode = ""
        off_tier = ""
    else:
        return normalize_reasoning(None)

    if style == "top_enum" and not can_disable and notes:
        pass
    if style == "top_enum" and can_disable and "无关闭档" in " ".join(notes):
        notes = [n for n in notes if "无关闭档" not in n]
    if style == "switch" and budget_field:
        notes.append(f"思考预算上限 {budget_max}（{budget_field}）")

    note = "；".join(dict.fromkeys(n.strip() for n in notes if n.strip()))
    return {
        "supported": style != "none",
        "style": style,
        "field": field,
        "tiers": tiers,
        "canDisable": can_disable,
        "disableMode": disable_mode,
        "offTier": off_tier,
        "switchField": switch,
        "budgetField": budget_field,
        "budgetMax": budget_max,
        "note": note[:240],
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--legacy-dir", default=os.getenv("ABZ_LEGACY_DIR", os.path.expanduser("~/Desktop/Abzmdbzb_Api/Abzmdbzb")))
    ap.add_argument("--out", default=os.path.expanduser("~/.abzmdbzb-gateway/model_meta.json"))
    ap.add_argument("--public-url", default="http://127.0.0.1:8787")
    args = ap.parse_args()

    root = Path(args.legacy_dir).expanduser().resolve()
    gateway_dir = root / "gateway"
    sys.path.insert(0, str(gateway_dir))
    os.chdir(root)
    try:
        from dotenv import load_dotenv
        load_dotenv(root / ".env")
    except Exception:
        pass

    try:
        from app import nvidia_docs_scraper as nds
        nds.load_metadata_snapshot()
    except Exception as e:
        print(f"[warn] NVIDIA 文档快照加载失败：{e}", file=sys.stderr)
    import importlib
    for name in ("amd_doc_sync", "agnes_doc_sync"):
        try:
            importlib.import_module(f"app.{name}").load_snapshot()
        except Exception as e:
            print(f"[warn] {name} 快照加载失败：{e}", file=sys.stderr)

    ids = fetch_active_ids(args.public_url) or load_db_ids()
    overrides, caps = load_db_meta()

    from app import api_spec
    from app import model_catalog as mc
    from app.nim_models import NIM_MODEL_CATALOG

    models = {}
    for mid in ids:
        info = NIM_MODEL_CATALOG.get(mid)
        try:
            mtype = mc._classify_model_type(mid, info)
        except Exception:
            mtype = "chat"
        try:
            spec = api_spec.thinking_spec(mid, mtype, info)
        except Exception as e:
            print(f"[warn] {mid} thinking_spec 失败：{e}", file=sys.stderr)
            spec = None
        o = overrides.get(mid) or {}
        c = caps.get(mid) or {}
        ctx = int(o.get("context_length") or c.get("context_length") or (info.context_length if info else 0) or 0)
        max_out = int(o.get("max_output_tokens") or c.get("max_output_tokens") or (info.max_output_tokens if info else 0) or 0)
        models[mid] = {
            "contextLength": ctx if ctx > 0 else 0,
            "maxOutputTokens": max_out if max_out > 0 else 0,
            "reasoning": normalize_reasoning(spec),
        }

    payload = {
        "generatedAt": datetime.now(timezone.utc).isoformat(),
        "models": models,
    }
    out = Path(args.out).expanduser()
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_suffix(out.suffix + ".tmp")
    tmp.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    os.replace(tmp, out)
    print(f"已导出 {len(models)} 个模型元数据 → {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())