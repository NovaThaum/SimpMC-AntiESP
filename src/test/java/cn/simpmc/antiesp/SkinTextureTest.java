package cn.simpmc.antiesp;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class SkinTextureTest {
  @Test
  void onlyAllowsMojangTextureHostAndUpgradesLegacyHttp() {
    String path = "/texture/" + "a".repeat(64);
    var source = texture("http://textures.minecraft.net" + path).source();
    assertEquals("https://textures.minecraft.net" + path, source.url().toString());
    assertTrue(source.slim());
    for (String url :
        new String[] {
          "http://127.0.0.1" + path,
          "https://textures.minecraft.net.evil.test" + path,
          "https://textures.minecraft.net:443" + path,
          "https://textures.minecraft.net@localhost" + path,
          "https://textures.minecraft.net" + path + "?q=1",
          "file:///etc/passwd"
        }) assertThrows(IllegalArgumentException.class, () -> texture(url).source());
  }

  @Test
  void limitsPropertySizeAndRejectsMalformedData() {
    assertThrows(IllegalArgumentException.class, () -> new SkinTexture("x".repeat(16385), null));
    assertThrows(IllegalArgumentException.class, () -> new SkinTexture("x", "x".repeat(4097)));
    assertThrows(RuntimeException.class, () -> new SkinTexture("bad", null).source());
  }

  private static SkinTexture texture(String url) {
    return new SkinTexture(
        Base64.getEncoder()
            .encodeToString(
                ("{\"textures\":{\"SKIN\":{\"url\":\""
                        + url
                        + "\",\"metadata\":{\"model\":\"slim\"}}}}")
                    .getBytes(StandardCharsets.UTF_8)),
        "sig");
  }
}
