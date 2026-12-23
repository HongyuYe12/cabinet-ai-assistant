"""Export a trained SegFormer checkpoint for later Java/ONNX Runtime integration."""
from __future__ import annotations

import argparse
from pathlib import Path

import torch
from transformers import SegformerForSemanticSegmentation


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--checkpoint", default="ml/artifacts/segformer-floorplan")
    parser.add_argument("--output", default="ml/artifacts/floorplan-segformer.onnx")
    parser.add_argument("--image-size", type=int, default=512)
    args = parser.parse_args()
    model = SegformerForSemanticSegmentation.from_pretrained(args.checkpoint).eval().cpu()
    sample = torch.randn(1, 3, args.image_size, args.image_size)
    output = Path(args.output); output.parent.mkdir(parents=True, exist_ok=True)
    torch.onnx.export(model, (sample,), output, input_names=["pixel_values"], output_names=["logits"],
                      dynamic_axes={"pixel_values": {0: "batch"}, "logits": {0: "batch"}},
                      opset_version=17)
    print(f"Exported {output}")


if __name__ == "__main__":
    main()
