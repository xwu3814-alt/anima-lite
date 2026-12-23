#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""给本地提示词库补 description：从 Anima calibration 的标签定义里取（内容源自 Danbooru wiki）。

- 只填 description 为空的词条，已有描述（包括手工写的中文）保留不动；
- 优先取中文定义（definition_zh / 中文的 definition），其次 wiki_en / definition；
- 同时更新 data/prompt_library/seed.json 和 library.json（保持恢复种子也带描述）；
- 不联网；需要 Python 3 + PyYAML（pip install pyyaml）。

用法：
  python tools/enrich_prompt_descriptions.py
  python tools/enrich_prompt_descriptions.py --anima="D:/AI/Anima" --dry-run
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import re
import sys
from pathlib import Path

try:
    import yaml
except ImportError as exc:  # pragma: no cover
    print("缺少依赖：需要 PyYAML（pip install pyyaml）", file=sys.stderr)
    print(f"原始错误：{exc}", file=sys.stderr)
    sys.exit(1)

PROJECT_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_ANIMA = Path("D:/AI/Anima")


def has_cjk(text: str) -> bool:
    return any("\u4e00" <= ch <= "\u9fff" for ch in text or "")


def clean(text: str) -> str:
    text = str(text or "").replace("\r", " ").replace("\n", " ")
    text = re.sub(r"\s+", " ", text).strip()
    return text


def collect_definitions(anima: Path, wanted: set[str]) -> dict[str, str]:
    """扫描 calibration/**/*.yaml；优先中文定义，缺则用英文 wiki 文本。"""
    best: dict[str, str] = {}
    score: dict[str, int] = {}

    def consider(tag: str, value: str, rank: int) -> None:
        value = clean(value)
        if not value or tag not in wanted:
            return
        if rank > score.get(tag, -1):
            best[tag] = value
            score[tag] = rank

    for path in (anima / "calibration").rglob("*.yaml"):
        try:
            doc = yaml.safe_load(path.read_text(encoding="utf-8"))
        except Exception:  # noqa: BLE001
            continue

        def walk(node) -> None:
            if isinstance(node, dict):
                for key, value in node.items():
                    if isinstance(key, str) and key in wanted and isinstance(value, dict):
                        d_zh = value.get("definition_zh")
                        d = value.get("definition")
                        w_en = value.get("wiki_en")
                        if isinstance(d_zh, str) and has_cjk(d_zh):
                            consider(key, d_zh, 40)
                        if isinstance(d, str) and has_cjk(d):
                            consider(key, d, 30)
                        if isinstance(w_en, str) and w_en.strip():
                            consider(key, w_en, 20)
                        if isinstance(d, str) and d.strip():
                            consider(key, d, 10)
                    walk(value)
            elif isinstance(node, list):
                for item in node:
                    walk(item)

        walk(doc)
    return best


def load(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8"))


def save(path: Path, data: dict) -> None:
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def apply_descriptions(data: dict, definitions: dict[str, str]) -> int:
    changed = 0
    now = dt.datetime.now(dt.timezone.utc).astimezone().isoformat(timespec="seconds")
    for term in data.get("terms", []):
        tag = term.get("tag")
        if not tag or term.get("description", "").strip():
            continue
        desc = definitions.get(tag)
        if desc:
            term["description"] = desc
            term["updatedAt"] = now
            changed += 1
    if changed:
        data.setdefault("meta", {})["updatedAt"] = now
        data["meta"]["count"] = len(data.get("terms", []))
    return changed


def main() -> int:
    ap = argparse.ArgumentParser(description="从 Anima calibration 补提示词库 description")
    ap.add_argument("--anima", default=str(DEFAULT_ANIMA))
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    lib_dir = PROJECT_ROOT / "data" / "prompt_library"
    files = [lib_dir / "seed.json", lib_dir / "library.json"]
    for path in files:
        if not path.is_file():
            print(f"找不到 {path}", file=sys.stderr)
            return 1

    all_tags = set()
    for path in files:
        all_tags.update(t.get("tag") for t in load(path).get("terms", []) if t.get("tag"))

    definitions = collect_definitions(Path(args.anima), all_tags)
    print(f"calibration 中可用的定义：{len(definitions)} / {len(all_tags)}")
    total_changed = 0
    for path in files:
        data = load(path)
        n = apply_descriptions(data, definitions)
        total_changed += n
        print(f"{path.name}: 填入 {n} 条，剩余空白 "
              f"{sum(1 for t in data.get('terms', []) if not t.get('description', '').strip())}")
        if not args.dry_run and n:
            save(path, data)
    print(f"共修改 {total_changed} 条" + ("（dry-run，未写盘）" if args.dry_run else "（已写盘）"))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
