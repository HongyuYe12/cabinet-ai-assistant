"""Train a five-class floorplan segmentation model with a pretrained SegFormer."""
from __future__ import annotations

import argparse
import json
import random
from pathlib import Path

import numpy as np
import torch
import yaml
from PIL import Image
from torch import nn
from torch.utils.data import DataLoader, Dataset
from tqdm import tqdm
from transformers import SegformerForSemanticSegmentation, SegformerImageProcessor


def seed_everything(seed: int):
    random.seed(seed)
    np.random.seed(seed)
    torch.manual_seed(seed)
    if torch.cuda.is_available():
        torch.cuda.manual_seed_all(seed)


class FloorplanDataset(Dataset):
    def __init__(self, rows, processor, image_size, augment=False):
        self.rows = rows
        self.processor = processor
        self.image_size = image_size
        self.augment = augment

    def __len__(self):
        return len(self.rows)

    def __getitem__(self, index):
        row = self.rows[index]
        image = Image.open(row["image"]).convert("RGB")
        mask = Image.open(row["mask"]).convert("L")
        if self.augment and random.random() < 0.5:
            image = image.transpose(Image.Transpose.FLIP_LEFT_RIGHT)
            mask = mask.transpose(Image.Transpose.FLIP_LEFT_RIGHT)
        image = image.resize((self.image_size, self.image_size), Image.Resampling.BILINEAR)
        mask = mask.resize((self.image_size, self.image_size), Image.Resampling.NEAREST)
        pixels = self.processor(images=image, return_tensors="pt")["pixel_values"].squeeze(0)
        labels = torch.from_numpy(np.asarray(mask, dtype=np.int64)).long()
        return {"pixel_values": pixels, "labels": labels}


def load_rows(manifest: Path):
    rows = [json.loads(line) for line in manifest.read_text(encoding="utf-8").splitlines() if line.strip()]
    return ([row for row in rows if row["split"] == "train"],
            [row for row in rows if row["split"] == "val"],
            [row for row in rows if row["split"] == "test"])


@torch.no_grad()
def evaluate(model, loader, device, num_labels):
    model.eval()
    intersection = torch.zeros(num_labels, dtype=torch.float64, device=device)
    union = torch.zeros(num_labels, dtype=torch.float64, device=device)
    target_count = torch.zeros(num_labels, dtype=torch.float64, device=device)
    for batch in loader:
        pixels = batch["pixel_values"].to(device)
        labels = batch["labels"].to(device)
        logits = model(pixel_values=pixels).logits
        logits = nn.functional.interpolate(logits, size=labels.shape[-2:], mode="bilinear", align_corners=False)
        predictions = logits.argmax(1)
        for cls in range(num_labels):
            predicted = predictions == cls
            target = labels == cls
            intersection[cls] += (predicted & target).sum()
            union[cls] += (predicted | target).sum()
            target_count[cls] += target.sum()
    iou = intersection / union.clamp_min(1)
    dice = 2 * intersection / (union + intersection).clamp_min(1)
    return {"mean_iou": iou.mean().item(), "mean_dice": dice.mean().item(),
            "class_iou": iou.cpu().tolist(), "class_dice": dice.cpu().tolist(),
            "target_pixels": target_count.cpu().tolist()}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--config", default="ml/configs/floorplan_segformer.yaml")
    parser.add_argument("--manifest", default=None)
    parser.add_argument("--epochs", type=int, default=None)
    parser.add_argument("--include-pseudo", action="store_true")
    args = parser.parse_args()
    config = yaml.safe_load(Path(args.config).read_text(encoding="utf-8"))
    manifest = Path(args.manifest or config["manifest"])
    if args.include_pseudo:
        # Explicitly rebuild only when the user opts into automatic labels.
        import subprocess
        subprocess.run(["python", "ml/src/build_manifest.py", "--include-pseudo"], check=True)
    seed_everything(int(config["seed"]))
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    train_rows, val_rows, test_rows = load_rows(manifest)
    if not train_rows:
        raise SystemExit("No training rows. Run build_manifest.py and verify the dataset paths.")
    processor = SegformerImageProcessor(size={"height": config["image_size"], "width": config["image_size"]},
                                        do_resize=False, do_normalize=True)
    train_set = FloorplanDataset(train_rows, processor, config["image_size"], augment=True)
    val_set = FloorplanDataset(val_rows, processor, config["image_size"])
    test_set = FloorplanDataset(test_rows, processor, config["image_size"])
    loader_args = {"batch_size": config["batch_size"], "num_workers": config["num_workers"],
                   "pin_memory": device.type == "cuda"}
    train_loader = DataLoader(train_set, shuffle=True, **loader_args)
    val_loader = DataLoader(val_set, shuffle=False, **loader_args)
    test_loader = DataLoader(test_set, shuffle=False, **loader_args)

    model = SegformerForSemanticSegmentation.from_pretrained(
        config["model_name"], num_labels=config["num_labels"], ignore_mismatched_sizes=True).to(device)
    optimizer = torch.optim.AdamW(model.parameters(), lr=float(config["learning_rate"]),
                                  weight_decay=float(config["weight_decay"]))
    epochs = args.epochs or int(config["epochs"])
    output_dir = Path(config["output_dir"]); output_dir.mkdir(parents=True, exist_ok=True)
    best_iou = -1
    for epoch in range(1, epochs + 1):
        model.train(); loss_sum = 0.0
        progress = tqdm(train_loader, desc=f"epoch {epoch}/{epochs}")
        for batch in progress:
            pixels = batch["pixel_values"].to(device); labels = batch["labels"].to(device)
            logits = model(pixel_values=pixels).logits
            logits = nn.functional.interpolate(logits, size=labels.shape[-2:], mode="bilinear", align_corners=False)
            loss = nn.functional.cross_entropy(logits, labels)
            optimizer.zero_grad(set_to_none=True); loss.backward(); optimizer.step()
            loss_sum += loss.item(); progress.set_postfix(loss=f"{loss.item():.4f}")
        metrics = evaluate(model, val_loader, device, config["num_labels"]) if val_rows else {"mean_iou": 0.0}
        print(json.dumps({"epoch": epoch, "train_loss": loss_sum / max(1, len(train_loader)), "val": metrics}, ensure_ascii=False))
        if metrics["mean_iou"] > best_iou:
            best_iou = metrics["mean_iou"]
            model.save_pretrained(output_dir); processor.save_pretrained(output_dir)
            (output_dir / "best_metrics.json").write_text(json.dumps(metrics, indent=2), encoding="utf-8")
    if test_rows:
        final = evaluate(model, test_loader, device, config["num_labels"])
        (output_dir / "test_metrics.json").write_text(json.dumps(final, indent=2), encoding="utf-8")
        print("test", json.dumps(final, ensure_ascii=False))


if __name__ == "__main__":
    main()
