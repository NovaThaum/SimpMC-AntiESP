package cn.simpmc.antiesp.core;

public record BlockPos(int x, int y, int z) {
  public long chunkKey() {
    return chunkKey(x >> 4, z >> 4);
  }

  public static long chunkKey(int x, int z) {
    return (x & 0xffffffffL) | ((long) z << 32);
  }

  public BlockPos offset(int dx, int dy, int dz) {
    return new BlockPos(x + dx, y + dy, z + dz);
  }
}
