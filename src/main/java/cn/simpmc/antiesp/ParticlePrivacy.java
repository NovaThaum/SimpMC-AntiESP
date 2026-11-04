package cn.simpmc.antiesp;

/** Conservative spatial attribution for particle packets, which carry no source entity ID. */
final class ParticlePrivacy {
  private ParticlePrivacy() {}

  static boolean overlapsHiddenEntity(
      double x,
      double y,
      double z,
      double spreadX,
      double spreadY,
      double spreadZ,
      double entityX,
      double entityY,
      double entityZ) {
    double rangeX = Math.abs(spreadX);
    double rangeY = Math.abs(spreadY);
    double rangeZ = Math.abs(spreadZ);
    return x + rangeX >= entityX - 0.65
        && x - rangeX <= entityX + 0.65
        && y + rangeY >= entityY - 0.25
        && y - rangeY <= entityY + 2.3
        && z + rangeZ >= entityZ - 0.65
        && z - rangeZ <= entityZ + 0.65;
  }
}
