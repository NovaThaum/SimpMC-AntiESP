package cn.simpmc.antiesp;

import com.google.gson.JsonParser;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;

record SkinTexture(String value, String signature) {
  SkinTexture {
    if (value == null
        || value.isEmpty()
        || value.length() > 16384
        || signature != null && signature.length() > 4096)
      throw new IllegalArgumentException("Invalid texture property size");
  }

  String key() {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException ex) {
      throw new AssertionError(ex);
    }
  }

  Source source() {
    var json =
        JsonParser.parseString(
                new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8))
            .getAsJsonObject();
    var skin = json.getAsJsonObject("textures").getAsJsonObject("SKIN");
    URI uri = URI.create(skin.get("url").getAsString());
    if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
        || !"textures.minecraft.net".equals(uri.getHost())
        || uri.getPort() != -1
        || uri.getUserInfo() != null
        || uri.getQuery() != null
        || uri.getFragment() != null
        || !uri.getPath().matches("/texture/[a-fA-F0-9]{32,64}"))
      throw new IllegalArgumentException("Only Mojang texture URLs are accepted");
    boolean slim =
        skin.has("metadata")
            && skin.getAsJsonObject("metadata").has("model")
            && "slim".equals(skin.getAsJsonObject("metadata").get("model").getAsString());
    return new Source(URI.create("https://textures.minecraft.net" + uri.getPath()), slim);
  }

  record Source(URI url, boolean slim) {}
}
