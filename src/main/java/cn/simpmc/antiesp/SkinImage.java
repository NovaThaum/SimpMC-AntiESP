package cn.simpmc.antiesp;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Only real base-layer faces are filled; overlays and unused slim-arm texels stay intact. */
final class SkinImage {
  private SkinImage() {}

  static byte[] fill(byte[] png, boolean slim) throws IOException {
    try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(png))) {
      var readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) throw new IOException("Skin is not an image");
      var reader = readers.next();
      try {
        reader.setInput(input);
        if (!reader.getFormatName().equalsIgnoreCase("png")
            || reader.getWidth(0) != 64
            || (reader.getHeight(0) != 32 && reader.getHeight(0) != 64))
          throw new IOException("Only 64x32 and 64x64 PNG skins are supported");
        BufferedImage decoded = reader.read(0);
        BufferedImage image =
            new BufferedImage(64, decoded.getHeight(), BufferedImage.TYPE_INT_ARGB);
        image.setRGB(
            0,
            0,
            64,
            decoded.getHeight(),
            decoded.getRGB(0, 0, 64, decoded.getHeight(), null, 0, 64),
            0,
            64);
        boolean changed = box(image, 0, 0, 8, 8, 8);
        changed |= box(image, 16, 16, 8, 12, 4);
        changed |= box(image, 0, 16, 4, 12, 4);
        changed |= box(image, 40, 16, slim ? 3 : 4, 12, 4);
        if (image.getHeight() == 64) {
          changed |= box(image, 16, 48, 4, 12, 4);
          changed |= box(image, 32, 48, slim ? 3 : 4, 12, 4);
        }
        if (!changed) return null;
        var output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", output)) throw new IOException("PNG encoder unavailable");
        return output.toByteArray();
      } finally {
        reader.dispose();
      }
    }
  }

  private static boolean box(BufferedImage image, int u, int v, int w, int h, int d) {
    boolean changed = rectangle(image, u + d, v, w, d);
    changed |= rectangle(image, u + d + w, v, w, d);
    changed |= rectangle(image, u, v + d, d, h);
    changed |= rectangle(image, u + d, v + d, w, h);
    changed |= rectangle(image, u + d + w, v + d, d, h);
    changed |= rectangle(image, u + 2 * d + w, v + d, w, h);
    return changed;
  }

  private static boolean rectangle(BufferedImage image, int x, int y, int w, int h) {
    boolean changed = false;
    for (int row = y; row < y + h; row++)
      for (int col = x; col < x + w; col++)
        if ((image.getRGB(col, row) >>> 24) != 255) {
          image.setRGB(col, row, 0xff000000);
          changed = true;
        }
    return changed;
  }
}
