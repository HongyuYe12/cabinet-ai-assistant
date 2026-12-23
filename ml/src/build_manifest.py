"""Build a common JSONL manifest from the generated and reviewed datasets."""
from __future__ import annotations

import argparse
import json
from pathlib import Path


def add_pair(rows, image: Path, mask: Path, split: str, source: str, verified: bool):
    if image.exists() and mask.exists():
        rows.append({"id": image.stem, "image": str(image), "mask": str(mask),
                     "split": split, "source": source, "verified": verified})


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", default=".")
    parser.add_argument("--output", default="ml/data/floorplan_manifest.jsonl")
    parser.add_argument("--include-pseudo", action="store_true",
                        help="include real images whose masks are still automatic pseudo-labels")
    args = parser.parse_args()
    root = Path(args.root).resolve()
    rows = []

    synthetic = root / "datasets" / "synthetic-floorplans-v1"
    for split in ("train", "val", "test"):
        for image in sorted((synthetic / "images" / split).glob("*.png")):
            add_pair(rows, image, synthetic / "masks" / split / image.name,
                     split, "synthetic", True)

    real = root / "datasets" / "real-floorplans-working-v1"
    verified_dir = real / "masks_verified"
    pseudo_dir = real / "masks_pseudo"
    for image in sorted((real / "images").glob("*.png")):
        verified = verified_dir / image.name
        pseudo = pseudo_dir / image.name
        if verified.exists():
            add_pair(rows, image, verified, "train", "real", True)
        elif args.include_pseudo and pseudo.exists():
            add_pair(rows, image, pseudo, "train", "real-pseudo", False)

    output = root / args.output
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open("w", encoding="utf-8") as stream:
        for row in rows:
            stream.write(json.dumps(row, ensure_ascii=False) + "\n")
    counts = {}
    for row in rows:
        counts[row["split"]] = counts.get(row["split"], 0) + 1
    print(f"Wrote {len(rows)} samples to {output}")
    print("Splits:", counts)
    print("Verified real samples:", sum(row["source"] == "real" for row in rows))


if __name__ == "__main__":
    main()
