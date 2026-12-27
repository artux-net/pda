#!/usr/bin/env python3
"""Generates the offline prologue content bundle consumed by OfflineContent.kt.

Sources:
  --quests-dir   clone of artux-net/pda-quests (raw story format: info.json,
                 chapter_N.json with a "stages" list, maps/*.json)
  --static-dir   clone of artux-net/pda-files (stage background JPGs under
                 static/story/prologue/screen)

Output (app/src/main/assets/offline/):
  story_prologue_ru.json / story_prologue_en.json - StoryDto wire JSON,
      the exact shape the app's swagger-generated net.artux.pdanetwork.model
      classes parse (same JSON the backend's GET story/{id} returns).
  items.json - ItemsContainer wire JSON with catalog entries for every baseId
      the prologue references. The real catalog lives in the production
      database and is not public, so titles/stats here are authored from
      story context; baseIds and item types are what quest logic matches on.
  backgrounds/story/prologue/screen/*.jpg - copied verbatim.
"""

import argparse
import json
import shutil
from pathlib import Path

STAGE_WIRE_KEYS = [
    "id", "type_stage", "background", "title", "message", "type_message",
    "texts", "transfers", "actions", "data",
]
MAP_WIRE_KEYS = ["id", "title", "tmx", "defPos", "points", "spawns"]

LOCALES = [
    ("ru", "story_1_Prologue_Public"),
    ("en", "story_1_Prologue_Public_EN"),
]

# Authored offline catalog for the baseIds the prologue adds/removes
# (0,1,2,8,11,13,14,27,29,31,38,40,71,81,84,85,87,89 - see the test that
# enforces this coverage). The real catalog lives in the production database
# and is not public, so titles/stats are authored from story context: where
# each id is granted (Коммунист's gift, Аркадий's shop, corpse loot) and the
# items the prologue texts mention. Quest logic only matches baseIds and
# types, so only those need to be right.
# Types follow ItemType.typeId semantics: 0=PISTOL 1=RIFLE 2=BULLET
# 3=ARTIFACT 4=ARMOR 5=DETECTOR 6=MEDICINE 7=ITEM.
ITEM_CATALOG = {
    "weapons": [
        {"id": None, "type": "PISTOL", "icon": None, "title": "ПМ", "baseId": 0,
         "weight": 0.8, "price": 900, "quantity": 1, "precision": 0.6, "speed": 1.0,
         "damage": 25.0, "condition": 1.0, "bulletQuantity": 8, "bulletId": 29,
         "distance": 50.0, "sounds": None, "equipped": False},
        {"id": None, "type": "RIFLE", "icon": None, "title": "СВД", "baseId": 2,
         "weight": 4.3, "price": 12000, "quantity": 1, "precision": 0.9, "speed": 0.6,
         "damage": 65.0, "condition": 1.0, "bulletQuantity": 10, "bulletId": 40,
         "distance": 200.0, "sounds": None, "equipped": False},
        {"id": None, "type": "RIFLE", "icon": None, "title": "Обрез", "baseId": 8,
         "weight": 2.8, "price": 2000, "quantity": 1, "precision": 0.4, "speed": 0.8,
         "damage": 45.0, "condition": 1.0, "bulletQuantity": 2, "bulletId": 29,
         "distance": 30.0, "sounds": None, "equipped": False},
    ],
    "armors": [
        {"id": None, "type": "ARMOR", "icon": None, "title": "Плащ «Ветер странствий»", "baseId": 1,
         "weight": 3.0, "price": 2000, "quantity": 1, "thermalProtection": 10.0,
         "electricProtection": 10.0, "chemicalProtection": 10.0, "radioProtection": 10.0,
         "psyProtection": 0.0, "condition": 1.0, "equipped": False},
        {"id": None, "type": "ARMOR", "icon": None, "title": "Куртка новичка", "baseId": 13,
         "weight": 2.0, "price": 800, "quantity": 1, "thermalProtection": 5.0,
         "electricProtection": 5.0, "chemicalProtection": 5.0, "radioProtection": 5.0,
         "psyProtection": 0.0, "condition": 1.0, "equipped": False},
        {"id": None, "type": "ARMOR", "icon": None, "title": "Зип-куртка", "baseId": 14,
         "weight": 2.5, "price": 1200, "quantity": 1, "thermalProtection": 8.0,
         "electricProtection": 8.0, "chemicalProtection": 8.0, "radioProtection": 8.0,
         "psyProtection": 0.0, "condition": 1.0, "equipped": False},
    ],
    "bullets": [
        {"id": None, "type": "BULLET", "icon": None, "title": "Патроны 9x18 ПМ", "baseId": 29,
         "weight": 0.01, "price": 30, "quantity": 1},
        {"id": None, "type": "BULLET", "icon": None, "title": "Патроны 5x45", "baseId": 38,
         "weight": 0.01, "price": 40, "quantity": 1},
        {"id": None, "type": "BULLET", "icon": None, "title": "Патроны 7.62x54", "baseId": 40,
         "weight": 0.02, "price": 60, "quantity": 1},
    ],
    "medicines": [
        {"id": None, "type": "MEDICINE", "icon": None, "title": "Аптечка", "baseId": 31,
         "weight": 0.3, "price": 250, "quantity": 1, "stamina": 0.0, "radiation": -10.0,
         "health": 50.0},
        {"id": None, "type": "MEDICINE", "icon": None, "title": "Антирад-инъекция", "baseId": 81,
         "weight": 0.1, "price": 400, "quantity": 1, "stamina": 0.0, "radiation": -50.0,
         "health": 0.0},
        {"id": None, "type": "MEDICINE", "icon": None, "title": "Бинт", "baseId": 87,
         "weight": 0.05, "price": 100, "quantity": 1, "stamina": 0.0, "radiation": 0.0,
         "health": 10.0},
        {"id": None, "type": "MEDICINE", "icon": None, "title": "Антибиотик", "baseId": 84,
         "weight": 0.1, "price": 200, "quantity": 1, "stamina": 0.0, "radiation": 0.0,
         "health": 20.0},
    ],
    "detectors": [
        {"id": None, "type": "DETECTOR", "icon": None, "title": "Детектор «Отклик»", "baseId": 11,
         "weight": 0.2, "price": 500, "quantity": 1, "detectorType": "SIMPLE",
         "equipped": False},
    ],
    "usual": [
        {"id": None, "type": "ITEM", "icon": None, "title": "ПДА", "baseId": 27,
         "weight": 0.5, "price": 0, "quantity": 1},
        {"id": None, "type": "ITEM", "icon": None, "title": "Водка «Казанки»", "baseId": 89,
         "weight": 0.5, "price": 150, "quantity": 1},
        {"id": None, "type": "ITEM", "icon": None, "title": "Хлеб", "baseId": 85,
         "weight": 0.3, "price": 60, "quantity": 1},
    ],
    "artifacts": [
        {"id": None, "type": "ARTIFACT", "icon": None, "title": "Артефакт «Душа»", "baseId": 71,
         "weight": 0.5, "price": 4000, "quantity": 1, "health": 0, "radio": 30,
         "damage": 0, "bleeding": -8, "thermal": 15},
    ],
}


def clean_stage(stage: dict) -> dict:
    out = {key: stage.get(key) for key in STAGE_WIRE_KEYS}
    for text in out["texts"] or []:
        text.pop("editor", None)
    return out


def convert_story(quests_dir: Path, dir_name: str, locale: str) -> tuple[dict, dict]:
    story_dir = quests_dir / dir_name
    info = json.loads((story_dir / "info.json").read_text(encoding="utf-8"))

    chapters = {}
    for chapter_file in sorted(story_dir.glob("chapter_*.json")):
        raw = json.loads(chapter_file.read_text(encoding="utf-8"))
        chapters[str(raw["id"])] = {
            "id": raw["id"],
            "stages": {str(stage["id"]): clean_stage(stage) for stage in raw["stages"]},
        }

    maps = {}
    for map_file in sorted((story_dir / "maps").glob("*.json")):
        raw = json.loads(map_file.read_text(encoding="utf-8"))
        maps[str(raw["id"])] = {key: raw.get(key) for key in MAP_WIRE_KEYS}

    story_dto = {
        "id": info["id"],
        "title": info["title"],
        "desc": info.get("desc"),
        "icon": info.get("icon"),
        "needs": [],
        "access": info.get("access", "USER"),
        "chapters": chapters,
        "maps": maps,
        "missions": [],
        "locale": {"language": locale},
    }
    return story_dto, info


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--quests-dir", type=Path, required=True)
    parser.add_argument("--static-dir", type=Path, required=True)
    parser.add_argument("--out-dir", type=Path, default=Path(__file__).resolve().parent.parent / "app/src/main/assets/offline")
    args = parser.parse_args()

    out = args.out_dir
    out.mkdir(parents=True, exist_ok=True)

    for locale, dir_name in LOCALES:
        story_dto, info = convert_story(args.quests_dir, dir_name, locale)
        target = out / f"story_prologue_{locale}.json"
        target.write_text(json.dumps(story_dto, ensure_ascii=False), encoding="utf-8")
        print(f"{target} ({target.stat().st_size} bytes) - {info['title']}")

    items_target = out / "items.json"
    items_target.write_text(json.dumps(ITEM_CATALOG, ensure_ascii=False), encoding="utf-8")
    print(f"{items_target} ({items_target.stat().st_size} bytes)")

    backgrounds_src = args.static_dir / "static/story/prologue/screen"
    backgrounds_out = out / "backgrounds/story/prologue/screen"
    if backgrounds_out.exists():
        shutil.rmtree(backgrounds_out)
    backgrounds_out.mkdir(parents=True)
    copied = 0
    for image in sorted(backgrounds_src.glob("*.jpg")):
        shutil.copy2(image, backgrounds_out / image.name)
        copied += 1
    print(f"{backgrounds_out}: {copied} backgrounds")


if __name__ == "__main__":
    main()
