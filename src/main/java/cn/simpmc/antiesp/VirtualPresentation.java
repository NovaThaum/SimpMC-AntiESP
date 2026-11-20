package cn.simpmc.antiesp;

import cn.simpmc.antiesp.core.BlockPos;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import java.util.*;

/**
 * Packet-only holograms have no Bukkit tracker. Keep their latest presentation for LOS recovery.
 */
final class VirtualPresentation {
  final WrapperPlayServerSpawnEntity spawn;
  final Map<Integer, EntityData<?>> metadata = new TreeMap<>();
  WrapperPlayServerEntityEquipment equipment;
  boolean sent;
  boolean approved = true;

  VirtualPresentation(WrapperPlayServerSpawnEntity packet) {
    var p = packet.getPosition();
    spawn =
        new WrapperPlayServerSpawnEntity(
            packet.getEntityId(),
            packet.getUUID(),
            packet.getEntityType(),
            new Vector3d(p.x, p.y, p.z),
            packet.getPitch(),
            packet.getYaw(),
            packet.getHeadYaw(),
            packet.getData(),
            packet.getVelocity());
  }

  BlockPos position() {
    var p = spawn.getPosition();
    return new BlockPos((int) Math.floor(p.x), (int) Math.floor(p.y), (int) Math.floor(p.z));
  }

  void move(double x, double y, double z) {
    var p = spawn.getPosition();
    spawn.setPosition(new Vector3d(p.x + x, p.y + y, p.z + z));
  }

  void show(User user) {
    user.sendPacketSilently(spawn);
    if (!metadata.isEmpty())
      user.sendPacketSilently(
          new WrapperPlayServerEntityMetadata(
              spawn.getEntityId(), new ArrayList<>(metadata.values())));
    if (equipment != null) user.sendPacketSilently(equipment);
    sent = true;
  }

  void hide(User user) {
    if (sent) user.sendPacketSilently(new WrapperPlayServerDestroyEntities(spawn.getEntityId()));
    sent = false;
  }
}
