# 户型图分割训练工程

这个目录把成熟模型和你自己的数据、业务接口连接起来。第一阶段训练五类语义分割模型：

```text
0 background  1 wall  2 door  3 window  4 room
```

## 1. 安装环境

建议使用 Python 3.11 和独立虚拟环境。Windows PowerShell：

```powershell
cd C:\Users\hongy\Desktop\ai-2026-ai-roi-ai-cad-2\outputs\cabinet-ai-assistant
py -3.11 -m venv .venv-ml
.\.venv-ml\Scripts\Activate.ps1
python -m pip install --upgrade pip
pip install -r ml\requirements.txt
```

有 NVIDIA 显卡时，请根据 PyTorch 官网安装对应 CUDA 版本；没有显卡也可以用小批量在 CPU 上验证流程。

## 2. 生成数据清单

默认只使用200张合成数据和已经人工确认的真实标签：

```powershell
python ml\src\build_manifest.py
```

当前真实图片只有自动伪标签，人工审核后放入：

```text
datasets/real-floorplans-working-v1/masks_verified/
```

如果只是测试训练管道，可以显式加入伪标签：

```powershell
python ml\src\build_manifest.py --include-pseudo
```

## 3. 训练 SegFormer

```powershell
python ml\src\train_segformer.py --config ml\configs\floorplan_segformer.yaml --epochs 20
```

模型使用 `nvidia/mit-b0` 预训练权重，训练完成后输出到：

```text
ml/artifacts/segformer-floorplan/
```

重点看 `best_metrics.json` 和 `test_metrics.json`，不要只看训练 loss。门窗面积小，必须分别观察每一类 IoU/Dice。

## 4. 导出 ONNX

```powershell
python ml\src\export_onnx.py
```

下一步再把 `floorplan-segformer.onnx` 接入现有 Spring Boot 的 `/api/vision/floorplan`。当前 Java 接口继续保留启发式算法，模型推理完成后再切换为 ONNX 结果，便于回退和比较。

## 数据原则

- 合成数据用于打通流程，不能代表真实效果。
- 真实户型图先人工修正伪标签，再进入正式训练。
- 小红书等来源图片只在本地实验使用，确认授权后再用于公开或商业训练。
