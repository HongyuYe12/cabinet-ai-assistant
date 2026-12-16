# Cabinet Vision AI

基于 Java 21 与 Spring Boot 的橱柜设计和视觉分析系统，包含两个工作区：

- 设计工作区：解析 DXF 墙体图纸，结合预算、风格与电器尺寸生成布局建议和设计 DXF。
- 视觉工作区：分析户型图区域、提取 DXF 结构，并比较效果图与施工图之间的差异。

## 本地运行

```powershell
powershell -ExecutionPolicy Bypass -File .\run-with-ai.ps1
```

访问 <http://localhost:8081>。AI 服务的 API Key 通过启动脚本传入，不保存在代码或配置文件中。

## 视觉分析接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `POST` | `/api/vision/floorplan` | 检测墙体、门窗细线候选与封闭房间区域 |
| `POST` | `/api/vision/cad-structure` | 解析 ASCII DXF 的图层、图元、数量和坐标范围 |
| `POST` | `/api/vision/match` | 对齐两张图像并返回相似度、变化面积和差异热力图 |

户型图与图像匹配目前采用灰度阈值、形态学、连通区域和平移搜索等本地算法，无需额外视觉服务。输出适合辅助检查，复杂扫描图、透视变化和非标准制图符号仍需人工复核。

## 部署

- `docs/` 保存 GitHub Pages 使用的静态前端。
- Spring Boot 后端可使用 `Dockerfile` 与 `render.yaml` 部署到 Render。
- `AI_API_KEY` 通过部署环境变量配置。

## 构建与测试

```powershell
mvn test
mvn -DskipTests package
```

## 技术栈

- Java 21、Spring Boot、Maven
- HTML、CSS、JavaScript
- ASCII DXF 解析与生成
- Java2D 图像处理
- Docker、GitHub Pages、Render
