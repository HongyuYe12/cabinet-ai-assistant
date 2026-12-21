import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import javax.imageio.ImageIO;

/** Deterministic synthetic semantic-segmentation dataset generator. */
public class SyntheticFloorplanDatasetGenerator {
    private static final int SIZE = 768;
    private static final long BASE_SEED = 20261027L;
    private static final String[] ROOM_NAMES = {"KITCHEN", "LIVING", "DINING", "BEDROOM", "BATH", "STUDY"};
    private static final Color[] LABEL_COLORS = {
            new Color(250, 250, 250), new Color(30, 41, 59), new Color(245, 158, 11),
            new Color(14, 165, 233), new Color(187, 247, 208)
    };

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args.length == 0 ? "datasets/synthetic-floorplans-v1" : args[0]);
        List<String> metadata = new ArrayList<>();
        metadata.add("id,split,layout,rooms,doors,windows,wall_thickness,seed");
        for (int i = 0; i < 200; i++) {
            String split = i < 140 ? "train" : i < 170 ? "val" : "test";
            long seed = BASE_SEED + i * 7919L;
            Sample sample = generate(i, new Random(seed));
            String name = String.format("plan_%04d.png", i + 1);
            write(root.resolve("images").resolve(split).resolve(name), sample.image);
            write(root.resolve("masks").resolve(split).resolve(name), sample.mask);
            write(root.resolve("masks_color").resolve(split).resolve(name), colorize(sample.mask));
            metadata.add(String.join(",", String.valueOf(i + 1), split, sample.layout,
                    String.valueOf(sample.rooms), String.valueOf(sample.doors), String.valueOf(sample.windows),
                    String.valueOf(sample.wallThickness), String.valueOf(seed)));
        }
        Files.write(root.resolve("metadata.csv"), metadata, StandardCharsets.UTF_8);
        Files.writeString(root.resolve("classes.json"), """
                {
                  "0": "background",
                  "1": "wall",
                  "2": "door",
                  "3": "window",
                  "4": "room"
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(root.resolve("README.md"), """
                # Synthetic Floorplan Segmentation Dataset v1

                200 deterministic 768x768 PNG samples for semantic-segmentation prototyping.

                - train: 140
                - val: 30
                - test: 30
                - labels: 0 background, 1 wall, 2 door, 3 window, 4 room
                - masks/: single-channel class-index PNGs
                - masks_color/: visualization only; do not use as class-index targets

                The layouts are procedurally generated rectangular apartments with 2-9 rooms,
                connected internal doors, exterior windows, variable wall thickness, labels and light scan noise.
                Use this dataset to verify the training pipeline, then fine-tune with real manually labelled plans.
                """, StandardCharsets.UTF_8);
        System.out.println("Generated 200 samples at " + root.toAbsolutePath());
    }

    private static Sample generate(int id, Random random) {
        BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        BufferedImage mask = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_BYTE_GRAY);
        WritableRaster labels = mask.getRaster();
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int paper = 246 + random.nextInt(10);
        g.setColor(new Color(paper, paper, Math.min(255, paper + 2)));
        g.fillRect(0, 0, SIZE, SIZE);

        int marginX = 48 + random.nextInt(46), marginY = 48 + random.nextInt(46);
        int right = SIZE - 48 - random.nextInt(46), bottom = SIZE - 48 - random.nextInt(46);
        int thickness = 10 + random.nextInt(9);
        int cols = 2 + random.nextInt(2), rows = 1 + random.nextInt(3);
        if (rows == 1 && random.nextBoolean()) rows = 2;
        int[] xs = divisions(marginX, right, cols, random);
        int[] ys = divisions(marginY, bottom, rows, random);

        fillLabel(labels, marginX + thickness, marginY + thickness,
                right - marginX - thickness * 2, bottom - marginY - thickness * 2, 4);
        drawWall(g, labels, marginX, marginY, right - marginX, thickness, 1);
        drawWall(g, labels, marginX, bottom - thickness, right - marginX, thickness, 1);
        drawWall(g, labels, marginX, marginY, thickness, bottom - marginY, 1);
        drawWall(g, labels, right - thickness, marginY, thickness, bottom - marginY, 1);
        for (int c = 1; c < cols; c++) drawWall(g, labels, xs[c] - thickness / 2, marginY, thickness, bottom - marginY, 1);
        for (int r = 1; r < rows; r++) drawWall(g, labels, marginX, ys[r] - thickness / 2, right - marginX, thickness, 1);

        int doors = 0;
        for (int c = 1; c < cols; c++) for (int r = 0; r < rows; r++) {
            int length = 44 + random.nextInt(34);
            int start = safeStart(ys[r], ys[r + 1], length, thickness, random);
            verticalDoor(g, labels, xs[c], start, length, thickness, random.nextBoolean()); doors++;
        }
        for (int r = 1; r < rows; r++) for (int c = 0; c < cols; c++) {
            if (random.nextDouble() < 0.22) continue;
            int length = 44 + random.nextInt(34);
            int start = safeStart(xs[c], xs[c + 1], length, thickness, random);
            horizontalDoor(g, labels, start, ys[r], length, thickness, random.nextBoolean()); doors++;
        }

        int windows = 2 + random.nextInt(5);
        for (int i = 0; i < windows; i++) {
            int side = i < 2 ? i : random.nextInt(4);
            int length = 52 + random.nextInt(72);
            if (side < 2) {
                int x = safeStart(marginX, right, length, thickness, random);
                horizontalWindow(g, labels, x, side == 0 ? marginY : bottom - thickness, length, thickness);
            } else {
                int y = safeStart(marginY, bottom, length, thickness, random);
                verticalWindow(g, labels, side == 2 ? marginX : right - thickness, y, length, thickness);
            }
        }

        g.setFont(new Font("SansSerif", Font.PLAIN, 13 + random.nextInt(7)));
        g.setColor(new Color(100, 116, 139));
        int roomIndex = 0;
        for (int r = 0; r < rows; r++) for (int c = 0; c < cols; c++) {
            if (random.nextDouble() < 0.86) {
                String label = ROOM_NAMES[(roomIndex + id) % ROOM_NAMES.length];
                int cx = (xs[c] + xs[c + 1]) / 2, cy = (ys[r] + ys[r + 1]) / 2;
                g.drawString(label, cx - g.getFontMetrics().stringWidth(label) / 2, cy);
            }
            roomIndex++;
        }
        g.setColor(new Color(203, 213, 225));
        for (int i = 0; i < 60 + random.nextInt(100); i++) {
            int x = random.nextInt(SIZE), y = random.nextInt(SIZE);
            g.fillRect(x, y, 1, 1);
        }
        g.dispose();
        return new Sample(image, mask, "grid-" + cols + "x" + rows, cols * rows, doors, windows, thickness);
    }

    private static int[] divisions(int start, int end, int count, Random random) {
        int[] values = new int[count + 1]; values[0] = start; values[count] = end;
        for (int i = 1; i < count; i++) {
            int base = start + (end - start) * i / count;
            int jitter = Math.min(38, (end - start) / (count * 5));
            values[i] = base + random.nextInt(jitter * 2 + 1) - jitter;
        }
        return values;
    }

    private static int safeStart(int start, int end, int length, int padding, Random random) {
        int low = start + padding * 2 + 12, high = end - padding * 2 - length - 12;
        return high <= low ? (start + end - length) / 2 : low + random.nextInt(high - low + 1);
    }

    private static void drawWall(Graphics2D g, WritableRaster labels, int x, int y, int w, int h, int value) {
        g.setColor(new Color(30, 41, 59)); g.fillRect(x, y, w, h); fillLabel(labels, x, y, w, h, value);
    }

    private static void verticalDoor(Graphics2D g, WritableRaster labels, int x, int y, int length, int thickness, boolean flip) {
        g.setColor(new Color(250, 250, 250)); g.fillRect(x - thickness, y, thickness * 2, length);
        fillLabel(labels, x - thickness, y, thickness * 2, length, 2);
        g.setColor(new Color(146, 64, 14)); g.setStroke(new BasicStroke(3));
        int direction = flip ? -1 : 1;
        g.drawLine(x, y, x + direction * length, y + length);
        g.drawArc(flip ? x - length : x, y, length * 2, length * 2, flip ? 270 : 180, 45);
    }

    private static void horizontalDoor(Graphics2D g, WritableRaster labels, int x, int y, int length, int thickness, boolean flip) {
        g.setColor(new Color(250, 250, 250)); g.fillRect(x, y - thickness, length, thickness * 2);
        fillLabel(labels, x, y - thickness, length, thickness * 2, 2);
        g.setColor(new Color(146, 64, 14)); g.setStroke(new BasicStroke(3));
        int direction = flip ? -1 : 1;
        g.drawLine(x, y, x + length, y + direction * length);
        g.drawArc(x, flip ? y - length : y, length * 2, length * 2, flip ? 0 : 90, 45);
    }

    private static void horizontalWindow(Graphics2D g, WritableRaster labels, int x, int y, int length, int thickness) {
        g.setColor(new Color(224, 242, 254)); g.fillRect(x, y, length, thickness);
        fillLabel(labels, x, y, length, thickness, 3);
        g.setColor(new Color(2, 132, 199)); g.setStroke(new BasicStroke(2));
        g.drawLine(x, y + thickness / 3, x + length, y + thickness / 3);
        g.drawLine(x, y + thickness * 2 / 3, x + length, y + thickness * 2 / 3);
    }

    private static void verticalWindow(Graphics2D g, WritableRaster labels, int x, int y, int length, int thickness) {
        g.setColor(new Color(224, 242, 254)); g.fillRect(x, y, thickness, length);
        fillLabel(labels, x, y, thickness, length, 3);
        g.setColor(new Color(2, 132, 199)); g.setStroke(new BasicStroke(2));
        g.drawLine(x + thickness / 3, y, x + thickness / 3, y + length);
        g.drawLine(x + thickness * 2 / 3, y, x + thickness * 2 / 3, y + length);
    }

    private static void fillLabel(WritableRaster raster, int x, int y, int width, int height, int value) {
        int x0 = Math.max(0, x), y0 = Math.max(0, y), x1 = Math.min(SIZE, x + width), y1 = Math.min(SIZE, y + height);
        for (int yy = y0; yy < y1; yy++) for (int xx = x0; xx < x1; xx++) raster.setSample(xx, yy, 0, value);
    }

    private static BufferedImage colorize(BufferedImage mask) {
        BufferedImage output = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        WritableRaster labels = mask.getRaster();
        for (int y = 0; y < SIZE; y++) for (int x = 0; x < SIZE; x++) {
            int label = Math.max(0, Math.min(4, labels.getSample(x, y, 0)));
            output.setRGB(x, y, LABEL_COLORS[label].getRGB());
        }
        return output;
    }

    private static void write(Path path, BufferedImage image) throws IOException {
        Files.createDirectories(path.getParent()); ImageIO.write(image, "png", path.toFile());
    }

    private record Sample(BufferedImage image, BufferedImage mask, String layout,
                          int rooms, int doors, int windows, int wallThickness) { }
}
