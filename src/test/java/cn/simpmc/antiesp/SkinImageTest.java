package cn.simpmc.antiesp;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class SkinImageTest {
  @Test
  void fillsAllSixBodyPartsButPreservesOverlaysAndOpaqueColors() throws Exception {
    var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
    image.setRGB(9, 9, 0xff123456);
    image.setRGB(10, 9, 0x80123456);
    var result = ImageIO.read(new ByteArrayInputStream(SkinImage.fill(png(image), false)));
    for (int[] point : new int[][] {{8, 8}, {20, 20}, {4, 20}, {44, 20}, {20, 52}, {36, 52}})
      assertEquals(0xff000000, result.getRGB(point[0], point[1]));
    assertEquals(0xff123456, result.getRGB(9, 9));
    assertEquals(0xff000000, result.getRGB(10, 9));
    for (int[] point :
        new int[][] {{40, 8}, {20, 36}, {4, 36}, {44, 36}, {4, 52}, {52, 52}, {0, 0}})
      assertEquals(0, result.getRGB(point[0], point[1]));
    assertNull(SkinImage.fill(png(result), false));
  }

  @Test
  void slimArmUnusedColumnsStayTransparent() throws Exception {
    var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
    var result = ImageIO.read(new ByteArrayInputStream(SkinImage.fill(png(image), true)));
    assertEquals(0xff000000, result.getRGB(53, 20));
    assertEquals(0, result.getRGB(54, 20));
    assertEquals(0xff000000, result.getRGB(45, 52));
    assertEquals(0, result.getRGB(46, 52));
  }

  @Test
  void indexedPngCanProduceActualOpaqueBlackEvenWithoutBlackInPalette() throws Exception {
    var palette =
        new java.awt.image.IndexColorModel(
            8,
            2,
            new byte[] {(byte) 255, (byte) 255},
            new byte[] {0, 0},
            new byte[] {0, 0},
            new byte[] {0, (byte) 255});
    var image = new BufferedImage(64, 64, BufferedImage.TYPE_BYTE_INDEXED, palette);
    image.getRaster().setSample(9, 9, 0, 1);
    var result = ImageIO.read(new ByteArrayInputStream(SkinImage.fill(png(image), false)));
    assertEquals(0xff000000, result.getRGB(8, 8));
    assertEquals(0xffff0000, result.getRGB(9, 9));
    assertEquals(0, result.getRGB(40, 8) >>> 24);
  }

  @Test
  void supportsLegacyAndRejectsOversizeImagesBeforeDecoding() throws Exception {
    var legacy = new BufferedImage(64, 32, BufferedImage.TYPE_INT_ARGB);
    assertNotNull(SkinImage.fill(png(legacy), false));
    assertThrows(
        java.io.IOException.class,
        () -> SkinImage.fill(png(new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB)), false));
    assertThrows(java.io.IOException.class, () -> SkinImage.fill(new byte[] {1, 2, 3}, false));
  }

  static byte[] png(BufferedImage image) throws Exception {
    var output = new ByteArrayOutputStream();
    ImageIO.write(image, "png", output);
    return output.toByteArray();
  }
}
