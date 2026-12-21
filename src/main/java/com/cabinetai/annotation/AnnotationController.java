package com.cabinetai.annotation;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@RestController
@RequestMapping("/api/annotation")
@ConditionalOnProperty(name = "annotation.enabled", havingValue = "true")
public class AnnotationController {
    private static final Color[] COLORS = {
            new Color(250, 250, 250), new Color(30, 41, 59), new Color(245, 158, 11),
            new Color(14, 165, 233), new Color(187, 247, 208)
    };
    private final Path root;

    public AnnotationController(@Value("${annotation.dataset-root:datasets/real-floorplans-working-v1}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @GetMapping("/samples")
    public List<Map<String, Object>> samples() throws Exception {
        Path images = root.resolve("images");
        if (!Files.isDirectory(images)) throw new ResponseStatusException(NOT_FOUND, "没有找到本地真实户型数据集");
        List<Map<String, Object>> result = new ArrayList<>();
        try (var stream = Files.list(images)) {
            for (Path file : stream.filter(path -> path.getFileName().toString().endsWith(".png"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString())).toList()) {
                String id = file.getFileName().toString().replaceFirst("\\.png$", "");
                result.add(Map.of("id", id, "verified", Files.exists(root.resolve("masks_verified").resolve(id + ".png"))));
            }
        }
        return result;
    }

    @GetMapping(value = "/image/{id}", produces = MediaType.IMAGE_PNG_VALUE)
    public byte[] image(@PathVariable String id) throws Exception {
        return Files.readAllBytes(require(root.resolve("images"), id));
    }

    @GetMapping(value = "/mask/{id}", produces = MediaType.IMAGE_PNG_VALUE)
    public byte[] mask(@PathVariable String id) throws Exception {
        Path verified = root.resolve("masks_verified_color").resolve(safeId(id) + ".png");
        Path source = Files.exists(verified) ? verified : require(root.resolve("masks_color"), id);
        return Files.readAllBytes(source);
    }

    @PostMapping(value = "/mask/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> save(@PathVariable String id,
            @RequestBody Map<String, String> body) throws Exception {
        safeId(id);
        String dataUrl = body.getOrDefault("image", "");
        int comma = dataUrl.indexOf(',');
        if (comma < 0) throw new ResponseStatusException(BAD_REQUEST, "标签图片数据无效");
        BufferedImage color = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(dataUrl.substring(comma + 1))));
        if (color == null || color.getWidth() != 768 || color.getHeight() != 768) {
            throw new ResponseStatusException(BAD_REQUEST, "标签尺寸必须为 768×768");
        }
        BufferedImage labels = new BufferedImage(768, 768, BufferedImage.TYPE_BYTE_GRAY);
        WritableRaster raster = labels.getRaster();
        BufferedImage normalized = new BufferedImage(768, 768, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 768; y++) for (int x = 0; x < 768; x++) {
            int argb = color.getRGB(x, y);
            int label = ((argb >>> 24) & 255) < 16 ? 0 : nearest(argb);
            raster.setSample(x, y, 0, label);
            normalized.setRGB(x, y, COLORS[label].getRGB());
        }
        Path rawDir = root.resolve("masks_verified"), colorDir = root.resolve("masks_verified_color");
        Files.createDirectories(rawDir); Files.createDirectories(colorDir);
        ImageIO.write(labels, "png", rawDir.resolve(id + ".png").toFile());
        ImageIO.write(normalized, "png", colorDir.resolve(id + ".png").toFile());
        return ResponseEntity.ok(Map.of("id", id, "saved", true));
    }

    private Path require(Path directory, String id) {
        Path path = directory.resolve(safeId(id) + ".png").normalize();
        if (!path.startsWith(directory.normalize()) || !Files.exists(path)) throw new ResponseStatusException(NOT_FOUND, "样本不存在");
        return path;
    }

    private String safeId(String id) {
        if (id == null || !id.matches("real_\\d{4}")) throw new ResponseStatusException(BAD_REQUEST, "样本编号无效");
        return id;
    }

    private int nearest(int argb) {
        int r = (argb >> 16) & 255, g = (argb >> 8) & 255, b = argb & 255;
        int best = 0, bestDistance = Integer.MAX_VALUE;
        for (int i = 0; i < COLORS.length; i++) {
            int dr = r - COLORS[i].getRed(), dg = g - COLORS[i].getGreen(), db = b - COLORS[i].getBlue();
            int distance = dr * dr + dg * dg + db * db;
            if (distance < bestDistance) { bestDistance = distance; best = i; }
        }
        return best;
    }
}
