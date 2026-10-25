package cn.simpmc.antiesp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Used only by the single bounded skin worker, never by a packet or server thread. */
final class SkinNetwork {
  private long nextGenerate;

  byte[] download(URI uri) throws IOException {
    return request(uri, null, null, 15000);
  }

  SkinTexture generate(byte[] png, boolean slim, String key) throws IOException {
    long wait = nextGenerate - System.currentTimeMillis();
    if (wait > 0) {
      try {
        Thread.sleep(wait);
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        throw new IOException("Skin worker interrupted", ex);
      }
    }
    nextGenerate = System.currentTimeMillis() + 10000;
    var body = new JsonObject();
    body.addProperty("url", "data:image/png;base64," + Base64.getEncoder().encodeToString(png));
    body.addProperty("variant", slim ? "slim" : "classic");
    body.addProperty("visibility", "unlisted");
    var response =
        JsonParser.parseString(
                new String(
                    request(
                        URI.create("https://api.mineskin.org/v2/generate"),
                        body.toString().getBytes(StandardCharsets.UTF_8),
                        key,
                        90000),
                    StandardCharsets.UTF_8))
            .getAsJsonObject();
    if (response.has("rateLimit")) {
      var limit = response.getAsJsonObject("rateLimit");
      if (limit.has("next")) {
        var next = limit.getAsJsonObject("next");
        if (next.has("relative"))
          nextGenerate =
              System.currentTimeMillis()
                  + Math.clamp(next.get("relative").getAsLong(), 10000L, 60000L);
      }
    }
    if (!response.has("success") || !response.get("success").getAsBoolean())
      throw new IOException("MineSkin did not return a generated skin");
    var data = response.getAsJsonObject("skin").getAsJsonObject("texture").getAsJsonObject("data");
    return new SkinTexture(data.get("value").getAsString(), data.get("signature").getAsString());
  }

  private byte[] request(URI uri, byte[] body, String key, int timeout) throws IOException {
    var connection = (HttpURLConnection) uri.toURL().openConnection();
    connection.setInstanceFollowRedirects(false);
    connection.setConnectTimeout(5000);
    connection.setReadTimeout(timeout);
    connection.setRequestProperty("User-Agent", "SimpMC-AntiESP/skin-protection");
    try {
      if (body != null) {
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        if (key != null && !key.isBlank())
          connection.setRequestProperty("Authorization", "Bearer " + key);
        connection.setFixedLengthStreamingMode(body.length);
        try (var out = connection.getOutputStream()) {
          out.write(body);
        }
      }
      int code = connection.getResponseCode();
      if (code != 200) throw new IOException("Skin service HTTP " + code);
      if (connection.getContentLengthLong() > 65536)
        throw new IOException("Skin response too large");
      try (var input = connection.getInputStream()) {
        byte[] bytes = input.readNBytes(65537);
        if (bytes.length > 65536) throw new IOException("Skin response too large");
        return bytes;
      }
    } finally {
      connection.disconnect();
    }
  }
}
