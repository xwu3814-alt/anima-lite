#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""从 Anima 角色库生成 Java 项目用的「标准预览」缩略图。

数据来源（只读）：
  <anima>/character-db/data/<work>/<slug>/base/preview/preview.yaml
  preview.yaml 的 standard 段 → 该段的 image 文件。

输出：
  <project>/data/previews/<work>__<slug>__base.jpg   （JPEG，最长边 360，约 4–5 MB 共 208 张）
  文件名与 Java 侧 CharacterCard.id 的映射：id 中的 "/" 换成 "__" + ".jpg"。

用法（需要 Python 3 + PyYAML + Pillow；生成结果是提交进仓库的，组员运行 Java 不需要 Python）：
  python tools/sync_character_previews.py
  python tools/sync_character_previews.py --anima="D:/AI/Anima" --max=360 --quality=82
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

try:
    import yaml
    from PIL import Image
except ImportError as exc:  # pragma: no cover
    print("缺少依赖：需要 Python 3 + PyYAML + Pillow（pip install pyyaml pillow）", file=sys.stderr)
    print(f"原始错误：{exc}", file=sys.stderr)
    sys.exit(1)


PROJECT_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_ANIMA = Path("D:/AI/Anima")
UNSAFE_HINTS = (
    "nsfw", "nude", "naked", "explicit", "uncensored", "nipples", "pussy", "penis",
    "bikini", "swimsuit", "lingerie", "underwear", "boundage", "bondage", "bdsm", "rape",
)


def parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(description="从 Anima 生成角色标准预览缩略图")
    p.add_argument("--anima", default=str(DEFAULT_ANIMA), help="Anima 根目录（默认 D:/AI/Anima）")
    p.add_argument("--out", default=str(PROJECT_ROOT / "data" / "previews"), help="输出目录")
    p.add_argument("--max", type=int, default=360, help="缩略图最长边像素（默认 360）")
    p.add_argument("--quality", type=int, default=82, help="JPEG 质量（默认 82）")
    return p.parse_args()


def main() -> int:
    args = parse_args()
    anima = Path(args.anima)
    out = Path(args.out)
    snapshot = PROJECT_ROOT / "data" / "library" / "characters.json"
    if not snapshot.is_file():
        print(f"找不到角色快照：{snapshot}", file=sys.stderr)
        return 1
    data = json.loads(snapshot.read_text(encoding="utf-8"))
    characters = data.get("characters") or []
    out.mkdir(parents=True, exist_ok=True)

    made = skipped_no_yaml = skipped_no_standard = skipped_no_file = skipped_unsafe = 0
    skipped = []

    for character in characters:
        cid = character.get("id", "")
        parts = cid.split("/")
        if len(parts) != 3 or parts[2] != "base":
            skipped.append((cid, "id 不是 <work>/<slug>/base"))
            continue
        work, slug, _ = parts
        preview_yaml = anima / "character-db" / "data" / work / slug / "base" / "preview" / "preview.yaml"
        if not preview_yaml.is_file():
            skipped_no_yaml += 1
            skipped.append((cid, "没有 preview.yaml"))
            continue
        try:
            meta = yaml.safe_load(preview_yaml.read_text(encoding="utf-8")) or {}
        except Exception as exc:  # noqa: BLE001
            skipped.append((cid, f"preview.yaml 解析失败：{exc}"))
            continue
        standard = meta.get("standard") or {}
        if not isinstance(standard, dict) or not standard.get("image"):
            skipped_no_standard += 1
            skipped.append((cid, "没有 standard 段"))
            continue
        prompt = str(standard.get("prompt", "")).lower()
        if any(word in prompt for word in UNSAFE_HINTS):
            skipped_unsafe += 1
            skipped.append((cid, "standard 预览不满足导出条件"))
            continue
        source = preview_yaml.parent / standard["image"]
        if not source.is_file():
            skipped_no_file += 1
            skipped.append((cid, "standard 图片文件不存在"))
            continue
        try:
            image = Image.open(source).convert("RGB")
            image.thumbnail((args.max, args.max), Image.LANCZOS)
            target = out / (cid.replace("/", "__") + ".jpg")
            image.save(target, "JPEG", quality=args.quality, optimize=True)
            made += 1
        except Exception as exc:  # noqa: BLE001
            skipped.append((cid, f"图片处理失败：{exc}"))

    print(f"已生成 {made} 张标准预览 → {out}")
    print(f"跳过：无 yaml {skipped_no_yaml}，无 standard {skipped_no_standard}，"
          f"未找到文件 {skipped_no_file}，预览不适用 {skipped_unsafe}，其他 {len(skipped) - skipped_no_yaml - skipped_no_standard - skipped_no_file - skipped_unsafe}")
    for cid, reason in skipped[:20]:
        print(f"  - {cid}: {reason}")
    if len(skipped) > 20:
        print(f"  … 其余 {len(skipped) - 20} 条省略")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
