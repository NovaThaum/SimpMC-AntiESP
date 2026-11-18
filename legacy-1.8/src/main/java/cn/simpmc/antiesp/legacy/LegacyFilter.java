package cn.simpmc.antiesp.legacy;

import com.github.retrooper.packetevents.event.*;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.world.chunk.*;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientSettings;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import java.util.*;

final class LegacyFilter extends PacketListenerAbstract {
  private final LegacyPlugin plugin;

  LegacyFilter(LegacyPlugin plugin) {
    super(PacketListenerPriority.HIGHEST);
    this.plugin = plugin;
  }

  @Override
  public void onPacketReceive(PacketReceiveEvent e) {
    if (e.getUser().getUUID() == null) return;
    if (e.getPacketType() == PacketType.Play.Client.CLIENT_SETTINGS) {
      LegacyPlugin.Connection c = plugin.connection(e.getUser().getUUID());
      synchronized (c) {
        c.clientRange =
            Math.max(2, Math.min(32, new WrapperPlayClientSettings(e).getViewDistance()));
      }
    }
  }

  @Override
  public void onPacketSend(PacketSendEvent e) {
    if (e.isCancelled()
        || e.getUser() == null
        || e.getUser().getUUID() == null
        || !(e.getPacketType() instanceof PacketType.Play.Server)) return;
    LegacyPlugin.Connection c = plugin.connection(e.getUser().getUUID());
    synchronized (c) {
      try {
        PacketType.Play.Server type = (PacketType.Play.Server) e.getPacketType();
        if (c.failed) {
          e.setCancelled(true);
          return;
        }
        if (type == PacketType.Play.Server.RESPAWN) {
          c.terrain.clear();
          c.allowed.clear();
          c.ready = false;
          return;
        }
        if (type == PacketType.Play.Server.CHUNK_DATA) {
          WrapperPlayServerChunkData packet = new WrapperPlayServerChunkData(e);
          Column col = packet.getColumn();
          boolean empty = true;
          for (BaseChunk s : col.getChunks())
            if (s != null) {
              empty = false;
              break;
            }
          // Protocol 47 encodes unload as full column + zero section mask.
          if (col.isFullChunk() && empty) {
            c.terrain.unload(col.getX(), col.getZ());
            return;
          }
          boolean sky = hasSky(col.getChunks());
          packet.setColumn(c.terrain.accept(col, sky));
          e.markForReEncode(true);
          return;
        }
        if (type == PacketType.Play.Server.MAP_CHUNK_BULK) {
          WrapperPlayServerChunkDataBulk packet = new WrapperPlayServerChunkDataBulk(e);
          // Convert to individual sanitized columns; never forward original bulk bytes.
          e.setCancelled(true);
          for (int i = 0; i < packet.getX().length; i++) {
            BaseChunk[] sections = packet.getChunks()[i];
            Column col =
                new Column(
                    packet.getX()[i],
                    packet.getZ()[i],
                    true,
                    sections,
                    new TileEntity[0],
                    packet.getBiomeData()[i]);
            Column masked = c.terrain.accept(col, hasSky(sections));
            e.getUser().sendPacketSilently(new WrapperPlayServerChunkData(masked));
          }
          return;
        }
        if (type == PacketType.Play.Server.BLOCK_CHANGE) {
          WrapperPlayServerBlockChange p = new WrapperPlayServerBlockChange(e);
          c.terrain.block(p.getBlockPosition(), p.getBlockId());
          e.setCancelled(true);
          return;
        }
        if (type == PacketType.Play.Server.MULTI_BLOCK_CHANGE) {
          for (WrapperPlayServerMultiBlockChange.EncodedBlock b :
              new WrapperPlayServerMultiBlockChange(e).getBlocks())
            c.terrain.block(new Vector3i(b.getX(), b.getY(), b.getZ()), b.getBlockId());
          e.setCancelled(true);
          return;
        }
        if (type == PacketType.Play.Server.BLOCK_ENTITY_DATA) {
          WrapperPlayServerBlockEntityData p = new WrapperPlayServerBlockEntityData(e);
          c.terrain.tile(
              p.getPosition(),
              new WrapperPlayServerBlockEntityData(p.getPosition(), p.getType(), p.getNBT()));
          e.setCancelled(true);
          return;
        }
        if (type == PacketType.Play.Server.UPDATE_SIGN) {
          SignPacket p = new SignPacket(e);
          c.terrain.tile(p.position, p.detached());
          e.setCancelled(true);
          return;
        }
        if (type == PacketType.Play.Server.BLOCK_ACTION) {
          if (!c.ready
              || !c.terrain.visible(new WrapperPlayServerBlockAction(e).getBlockPosition()))
            e.setCancelled(true);
          return;
        }
        if (type == PacketType.Play.Server.BLOCK_BREAK_ANIMATION) {
          if (!c.ready
              || !c.terrain.visible(new WrapperPlayServerBlockBreakAnimation(e).getBlockPosition()))
            e.setCancelled(true);
          return;
        }
        if (type == PacketType.Play.Server.EXPLOSION) {
          WrapperPlayServerExplosion p = new WrapperPlayServerExplosion(e);
          int x = (int) Math.floor(p.getPosition().getX()),
              y = (int) Math.floor(p.getPosition().getY()),
              z = (int) Math.floor(p.getPosition().getZ());
          for (Vector3i offset : p.getRecords())
            c.terrain.block(
                new Vector3i(x + offset.getX(), y + offset.getY(), z + offset.getZ()), 0);
          p.setRecords(Collections.<Vector3i>emptyList());
          e.markForReEncode(true);
          return;
        }
        int id = entityId(type, e, c);
        if (id >= 0 && id != e.getUser().getEntityId() && (!c.ready || !c.allowed.contains(id))) {
          c.suppressed.add(id);
          e.setCancelled(true);
        }
      } catch (Exception ex) {
        e.setCancelled(true);
        c.failed = true;
        plugin.getLogger().log(java.util.logging.Level.SEVERE, "Legacy packet privacy failure", ex);
      }
    }
  }

  private static boolean hasSky(BaseChunk[] chunks) {
    for (BaseChunk chunk : chunks)
      if (chunk
          instanceof com.github.retrooper.packetevents.protocol.world.chunk.impl.v1_8.Chunk_v1_8)
        return ((com.github.retrooper.packetevents.protocol.world.chunk.impl.v1_8.Chunk_v1_8) chunk)
                .getSkyLight()
            != null;
    return true;
  }

  private int entityId(PacketType.Play.Server t, PacketSendEvent e, LegacyPlugin.Connection c) {
    switch (t) {
      case SPAWN_PLAYER:
        return new WrapperPlayServerSpawnPlayer(e).getEntityId();
      case SPAWN_LIVING_ENTITY:
        return new WrapperPlayServerSpawnLivingEntity(e).getEntityId();
      case SPAWN_ENTITY:
        return new WrapperPlayServerSpawnEntity(e).getEntityId();
      case SPAWN_PAINTING:
        return new WrapperPlayServerSpawnPainting(e).getEntityId();
      case SPAWN_EXPERIENCE_ORB:
        return new WrapperPlayServerSpawnExperienceOrb(e).getEntityId();
      case ENTITY_RELATIVE_MOVE:
        return new WrapperPlayServerEntityRelativeMove(e).getEntityId();
      case ENTITY_RELATIVE_MOVE_AND_ROTATION:
        return new WrapperPlayServerEntityRelativeMoveAndRotation(e).getEntityId();
      case ENTITY_ROTATION:
        return new WrapperPlayServerEntityRotation(e).getEntityId();
      case ENTITY_HEAD_LOOK:
        return new WrapperPlayServerEntityHeadLook(e).getEntityId();
      case ENTITY_TELEPORT:
        return new WrapperPlayServerEntityTeleport(e).getEntityId();
      case ENTITY_VELOCITY:
        return new WrapperPlayServerEntityVelocity(e).getEntityId();
      case ENTITY_EQUIPMENT:
        return new WrapperPlayServerEntityEquipment(e).getEntityId();
      case ENTITY_ANIMATION:
        return new WrapperPlayServerEntityAnimation(e).getEntityId();
      case ENTITY_STATUS:
        return new WrapperPlayServerEntityStatus(e).getEntityId();
      case ENTITY_EFFECT:
        return new WrapperPlayServerEntityEffect(e).getEntityId();
      case REMOVE_ENTITY_EFFECT:
        return new WrapperPlayServerRemoveEntityEffect(e).getEntityId();
      case UPDATE_ATTRIBUTES:
        return new WrapperPlayServerUpdateAttributes(e).getEntityId();
      case ENTITY_METADATA:
        WrapperPlayServerEntityMetadata p = new WrapperPlayServerEntityMetadata(e);
        for (EntityData<?> data : p.getEntityMetadata())
          if (data.getIndex() == 0
              && data.getValue() instanceof Byte
              && (((Byte) data.getValue()) & 0x20) != 0
              && p.getEntityId() != e.getUser().getEntityId()) {
            c.allowed.remove(p.getEntityId());
            e.getUser().sendPacketSilently(new WrapperPlayServerDestroyEntities(p.getEntityId()));
          }
        return p.getEntityId();
      case ATTACH_ENTITY:
        WrapperPlayServerAttachEntity a = new WrapperPlayServerAttachEntity(e);
        if (!allowed(c, e, a.getAttachedId()) || !allowed(c, e, a.getHoldingId()))
          e.setCancelled(true);
        return -1;
      case COLLECT_ITEM:
        WrapperPlayServerCollectItem i = new WrapperPlayServerCollectItem(e);
        if (!allowed(c, e, i.getCollectedEntityId()) || !allowed(c, e, i.getCollectorEntityId()))
          e.setCancelled(true);
        return -1;
      default:
        return -1;
    }
  }

  private boolean allowed(LegacyPlugin.Connection c, PacketSendEvent e, int id) {
    return id < 0 || id == e.getUser().getEntityId() || c.ready && c.allowed.contains(id);
  }

  /** 1.8 signs use their own packet, not block-entity NBT. Keep raw JSON intact. */
  static final class SignPacket extends PacketWrapper<SignPacket> {
    Vector3i position;
    String[] lines;

    SignPacket(PacketSendEvent e) {
      super(e);
    }

    SignPacket() {
      super(PacketType.Play.Server.UPDATE_SIGN);
    }

    @Override
    public void read() {
      position = readBlockPosition();
      lines = new String[4];
      for (int i = 0; i < 4; i++) lines[i] = readString(32767);
    }

    @Override
    public void write() {
      writeBlockPosition(position);
      for (String line : lines) writeString(line);
    }

    SignPacket detached() {
      SignPacket p = new SignPacket();
      p.position = position;
      p.lines = lines.clone();
      return p;
    }
  }
}
