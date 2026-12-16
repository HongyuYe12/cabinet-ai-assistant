package com.cabinetai.vision;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.springframework.stereotype.Service;

@Service
public class VisionAnalysisService {
    private static final int MAX_SIDE = 1000;
    private static final int DARK_PIXEL_THRESHOLD = 175;
    private static final int CHANGED_PIXEL_THRESHOLD = 38;
    private static final int[] NEIGHBOR_X = {1, -1, 0, 0};
    private static final int[] NEIGHBOR_Y = {0, 0, 1, -1};
    private static final Color[] ROOM_COLORS = {
        new Color(37, 99, 235),
        new Color(22, 163, 74),
        new Color(147, 51, 234),
        new Color(245, 158, 11)
    };

    public Map<String, Object> analyzeFloorPlan(byte[] bytes) throws Exception {
        BufferedImage image = scaleDown(read(bytes), MAX_SIDE);
        int width = image.getWidth();
        int height = image.getHeight();

        boolean[][] darkPixels = findDarkPixels(image);
        boolean[][] wallPixels = new boolean[height][width];
        boolean[][] thinPixels = new boolean[height][width];
        int wallPixelCount = classifyDarkPixels(darkPixels, wallPixels, thinPixels);

        int minimumRoomArea = Math.max(250, width * height / 350);
        List<Component> rooms = components(invert(dilate(wallPixels, 2)), minimumRoomArea).stream()
                .filter(component -> !component.touchesBorder)
                .limit(20)
                .toList();

        int maximumOpeningArea = Math.max(600, width * height / 120);
        List<Component> openings = components(thinPixels, 8).stream()
                .filter(component ->
                        !component.touchesBorder && component.area <= maximumOpeningArea)
                .limit(80)
                .toList();

        BufferedImage annotated = annotateFloorPlan(image, wallPixels, thinPixels, rooms);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("imageWidth", width);
        result.put("imageHeight", height);
        result.put(
                "wallCoveragePercent",
                round(wallPixelCount * 100.0 / (width * height)));
        result.put("roomRegionCount", rooms.size());
        result.put("doorWindowCandidateCount", openings.size());
        result.put("roomRegions", rooms.stream().map(Component::asMap).toList());
        result.put("annotatedImage", pngDataUrl(annotated));
        result.put(
                "legend",
                Map.of(
                        "red", "墙体候选",
                        "cyan", "门窗/细线候选",
                        "colorBlocks", "封闭房间区域"));
        result.put("method", "灰度阈值、形态学加粗与连通区域分析");
        result.put(
                "warnings",
                List.of("复杂彩色图纸、低清扫描和非标准符号需要人工复核或训练分割模型。"));
        return result;
    }

    public Map<String, Object> compare(byte[] referenceBytes, byte[] actualBytes)
            throws Exception {
        BufferedImage reference = fit(read(referenceBytes), 720, 540);
        BufferedImage actual = fit(read(actualBytes), 720, 540);
        Alignment alignment = findBestAlignment(reference, actual);

        BufferedImage heatmap = copy(actual);
        long totalDifference = 0;
        long changedPixels = 0;
        long comparedPixels = 0;

        for (int y = 0; y < actual.getHeight(); y++) {
            for (int x = 0; x < actual.getWidth(); x++) {
                int referenceX = x - alignment.offsetX;
                int referenceY = y - alignment.offsetY;
                if (!contains(reference, referenceX, referenceY)) {
                    continue;
                }

                int difference = Math.abs(
                        luminance(reference.getRGB(referenceX, referenceY))
                                - luminance(actual.getRGB(x, y)));
                totalDifference += difference;
                comparedPixels++;

                if (difference > CHANGED_PIXEL_THRESHOLD) {
                    changedPixels++;
                }
                if (difference > 18) {
                    double opacity = Math.min(0.84, 0.28 + difference / 330.0);
                    heatmap.setRGB(x, y, blend(heatmap.getRGB(x, y), 0xFFEF4444, opacity));
                }
            }
        }

        double meanDifference =
                comparedPixels == 0 ? 255 : totalDifference / (double) comparedPixels;
        double changedPercent =
                comparedPixels == 0 ? 100 : changedPixels * 100.0 / comparedPixels;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put(
                "similarityPercent",
                round(Math.max(0, 100.0 * (1.0 - meanDifference / 255.0))));
        result.put("changedAreaPercent", round(changedPercent));
        result.put(
                "alignment",
                Map.of("offsetX", alignment.offsetX, "offsetY", alignment.offsetY));
        result.put("differenceHeatmap", pngDataUrl(heatmap));
        result.put("method", "亮度归一化、平移对齐与像素差异热力图");
        result.put(
                "warnings",
                List.of("拍摄角度差异较大时应先透视校正；当前分数用于初筛，不替代工程验收。"));
        return result;
    }

    private boolean[][] findDarkPixels(BufferedImage image) {
        boolean[][] darkPixels = new boolean[image.getHeight()][image.getWidth()];
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                darkPixels[y][x] = luminance(image.getRGB(x, y)) < DARK_PIXEL_THRESHOLD;
            }
        }
        return darkPixels;
    }

    private int classifyDarkPixels(
            boolean[][] darkPixels, boolean[][] wallPixels, boolean[][] thinPixels) {
        int wallPixelCount = 0;
        for (int y = 0; y < darkPixels.length; y++) {
            for (int x = 0; x < darkPixels[0].length; x++) {
                if (!darkPixels[y][x]) {
                    continue;
                }
                wallPixels[y][x] = countNearby(darkPixels, x, y, 2) >= 8;
                thinPixels[y][x] = !wallPixels[y][x];
                if (wallPixels[y][x]) {
                    wallPixelCount++;
                }
            }
        }
        return wallPixelCount;
    }

    private BufferedImage annotateFloorPlan(
            BufferedImage image,
            boolean[][] wallPixels,
            boolean[][] thinPixels,
            List<Component> rooms) {
        BufferedImage annotated = copy(image);
        Graphics2D graphics = annotated.createGraphics();
        graphics.setComposite(AlphaComposite.SrcOver.derive(0.22f));

        for (int index = 0; index < rooms.size(); index++) {
            Component room = rooms.get(index);
            graphics.setColor(ROOM_COLORS[index % ROOM_COLORS.length]);
            graphics.fillRect(
                    room.minX,
                    room.minY,
                    room.maxX - room.minX + 1,
                    room.maxY - room.minY + 1);
        }
        graphics.dispose();

        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if (wallPixels[y][x]) {
                    annotated.setRGB(
                            x, y, blend(annotated.getRGB(x, y), 0xFFE11D48, 0.62));
                } else if (thinPixels[y][x]) {
                    annotated.setRGB(
                            x, y, blend(annotated.getRGB(x, y), 0xFF06B6D4, 0.70));
                }
            }
        }
        return annotated;
    }

    private Alignment findBestAlignment(BufferedImage reference, BufferedImage actual) {
        Alignment best = new Alignment(0, 0, Double.POSITIVE_INFINITY);
        for (int offsetY = -24; offsetY <= 24; offsetY += 4) {
            for (int offsetX = -24; offsetX <= 24; offsetX += 4) {
                best = betterAlignment(reference, actual, offsetX, offsetY, 5, best);
            }
        }

        int coarseX = best.offsetX;
        int coarseY = best.offsetY;
        for (int offsetY = coarseY - 3; offsetY <= coarseY + 3; offsetY++) {
            for (int offsetX = coarseX - 3; offsetX <= coarseX + 3; offsetX++) {
                best = betterAlignment(reference, actual, offsetX, offsetY, 3, best);
            }
        }
        return best;
    }

    private Alignment betterAlignment(
            BufferedImage reference,
            BufferedImage actual,
            int offsetX,
            int offsetY,
            int sampleStep,
            Alignment currentBest) {
        double error = sampledError(reference, actual, offsetX, offsetY, sampleStep);
        if (error < currentBest.error) {
            return new Alignment(offsetX, offsetY, error);
        }
        return currentBest;
    }

    private BufferedImage read(byte[] bytes) throws Exception {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        if (image == null) {
            throw new IllegalArgumentException("无法读取图片，请使用 PNG 或 JPG");
        }
        return image;
    }

    private BufferedImage scaleDown(BufferedImage image, int maxSide) {
        double scale =
                Math.min(1.0, maxSide / (double) Math.max(image.getWidth(), image.getHeight()));
        if (scale == 1.0) {
            return copy(image);
        }
        int width = Math.max(1, (int) (image.getWidth() * scale));
        int height = Math.max(1, (int) (image.getHeight() * scale));
        return resize(image, width, height);
    }

    private BufferedImage fit(BufferedImage image, int width, int height) {
        BufferedImage output = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = output.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, width, height);

        double scale =
                Math.min(
                        width / (double) image.getWidth(),
                        height / (double) image.getHeight());
        int scaledWidth = (int) (image.getWidth() * scale);
        int scaledHeight = (int) (image.getHeight() * scale);

        graphics.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(
                image,
                (width - scaledWidth) / 2,
                (height - scaledHeight) / 2,
                scaledWidth,
                scaledHeight,
                null);
        graphics.dispose();
        return output;
    }

    private BufferedImage resize(BufferedImage source, int width, int height) {
        BufferedImage output =
                new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = output.createGraphics();
        graphics.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(source, 0, 0, width, height, null);
        graphics.dispose();
        return output;
    }

    private BufferedImage copy(BufferedImage source) {
        BufferedImage output =
                new BufferedImage(
                        source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = output.createGraphics();
        graphics.drawImage(source, 0, 0, null);
        graphics.dispose();
        return output;
    }

    private int luminance(int rgb) {
        int red = (rgb >> 16) & 255;
        int green = (rgb >> 8) & 255;
        int blue = rgb & 255;
        return (int) (0.2126 * red + 0.7152 * green + 0.0722 * blue);
    }

    private int countNearby(boolean[][] mask, int x, int y, int radius) {
        int count = 0;
        int startY = Math.max(0, y - radius);
        int endY = Math.min(mask.length - 1, y + radius);
        int startX = Math.max(0, x - radius);
        int endX = Math.min(mask[0].length - 1, x + radius);

        for (int nearbyY = startY; nearbyY <= endY; nearbyY++) {
            for (int nearbyX = startX; nearbyX <= endX; nearbyX++) {
                if (mask[nearbyY][nearbyX]) {
                    count++;
                }
            }
        }
        return count;
    }

    private boolean[][] dilate(boolean[][] input, int radius) {
        int height = input.length;
        int width = input[0].length;
        boolean[][] output = new boolean[height][width];

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (!input[y][x]) {
                    continue;
                }
                for (int nearbyY = Math.max(0, y - radius);
                        nearbyY <= Math.min(height - 1, y + radius);
                        nearbyY++) {
                    for (int nearbyX = Math.max(0, x - radius);
                            nearbyX <= Math.min(width - 1, x + radius);
                            nearbyX++) {
                        output[nearbyY][nearbyX] = true;
                    }
                }
            }
        }
        return output;
    }

    private boolean[][] invert(boolean[][] input) {
        boolean[][] output = new boolean[input.length][input[0].length];
        for (int y = 0; y < input.length; y++) {
            for (int x = 0; x < input[0].length; x++) {
                output[y][x] = !input[y][x];
            }
        }
        return output;
    }

    private List<Component> components(boolean[][] mask, int minimumArea) {
        int height = mask.length;
        int width = mask[0].length;
        boolean[][] seen = new boolean[height][width];
        List<Component> result = new ArrayList<>();

        for (int startY = 0; startY < height; startY++) {
            for (int startX = 0; startX < width; startX++) {
                if (!mask[startY][startX] || seen[startY][startX]) {
                    continue;
                }
                Component component =
                        collectComponent(mask, seen, startX, startY, width, height);
                if (component.area >= minimumArea) {
                    result.add(component);
                }
            }
        }
        return result;
    }

    private Component collectComponent(
            boolean[][] mask,
            boolean[][] seen,
            int startX,
            int startY,
            int width,
            int height) {
        Component component = new Component(startX, startY);
        ArrayDeque<int[]> queue = new ArrayDeque<>();
        queue.add(new int[] {startX, startY});
        seen[startY][startX] = true;

        while (!queue.isEmpty()) {
            int[] point = queue.removeFirst();
            int x = point[0];
            int y = point[1];
            component.add(x, y, width, height);

            for (int index = 0; index < NEIGHBOR_X.length; index++) {
                int nearbyX = x + NEIGHBOR_X[index];
                int nearbyY = y + NEIGHBOR_Y[index];
                if (nearbyX >= 0
                        && nearbyY >= 0
                        && nearbyX < width
                        && nearbyY < height
                        && mask[nearbyY][nearbyX]
                        && !seen[nearbyY][nearbyX]) {
                    seen[nearbyY][nearbyX] = true;
                    queue.addLast(new int[] {nearbyX, nearbyY});
                }
            }
        }
        return component;
    }

    private double sampledError(
            BufferedImage reference,
            BufferedImage actual,
            int offsetX,
            int offsetY,
            int step) {
        long error = 0;
        long count = 0;
        for (int y = 0; y < actual.getHeight(); y += step) {
            for (int x = 0; x < actual.getWidth(); x += step) {
                int referenceX = x - offsetX;
                int referenceY = y - offsetY;
                if (contains(reference, referenceX, referenceY)) {
                    error += Math.abs(
                            luminance(reference.getRGB(referenceX, referenceY))
                                    - luminance(actual.getRGB(x, y)));
                    count++;
                }
            }
        }
        return count == 0 ? Double.POSITIVE_INFINITY : error / (double) count;
    }

    private boolean contains(BufferedImage image, int x, int y) {
        return x >= 0 && y >= 0 && x < image.getWidth() && y < image.getHeight();
    }

    private int blend(int base, int overlay, double alpha) {
        int baseRed = (base >> 16) & 255;
        int baseGreen = (base >> 8) & 255;
        int baseBlue = base & 255;
        int overlayRed = (overlay >> 16) & 255;
        int overlayGreen = (overlay >> 8) & 255;
        int overlayBlue = overlay & 255;

        int red = (int) (baseRed * (1 - alpha) + overlayRed * alpha);
        int green = (int) (baseGreen * (1 - alpha) + overlayGreen * alpha);
        int blue = (int) (baseBlue * (1 - alpha) + overlayBlue * alpha);
        return 0xFF000000 | (red << 16) | (green << 8) | blue;
    }

    private String pngDataUrl(BufferedImage image) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return "data:image/png;base64,"
                + Base64.getEncoder().encodeToString(output.toByteArray());
    }

    private double round(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private record Alignment(int offsetX, int offsetY, double error) {}

    private static class Component {
        private int area;
        private int minX;
        private int minY;
        private int maxX;
        private int maxY;
        private boolean touchesBorder;

        Component(int x, int y) {
            minX = x;
            maxX = x;
            minY = y;
            maxY = y;
        }

        void add(int x, int y, int width, int height) {
            area++;
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            touchesBorder |= x == 0 || y == 0 || x == width - 1 || y == height - 1;
        }

        Map<String, Object> asMap() {
            return Map.of(
                    "areaPixels", area,
                    "x", minX,
                    "y", minY,
                    "width", maxX - minX + 1,
                    "height", maxY - minY + 1);
        }
    }
}
