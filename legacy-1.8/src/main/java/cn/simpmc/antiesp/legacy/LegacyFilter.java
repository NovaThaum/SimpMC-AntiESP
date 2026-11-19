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
    super(PacketListenerPriority.MONITOR);
    this.plugin = plugin;
  }

  @Override
  public void onPacketReceive(PacketReceiveEvent e) {
    if (e.getUser().getUUID() == null) return;
    if (e.getPacketType() == PacketType.Play.Client.CLIENT_SETTINGS) {
      LegacyPlugin.Connection c = plugin.connection(e.getUser().getUUID());
      {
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
    // Keepalive has no world/entity data and must not wait behind large chunk jobs.
    if (e.getPacketType() == PacketType.Play.Server.KEEP_ALIVE
        || e.getPacketType() == PacketType.Play.Server.DISCONNECT) return;
    LegacyPlugin.Connection c = plugin.connection(e.getUser().getUUID());
    // Chunk data belongs to the observation position when the server enqueued it.
    // A later teleport must not make queued columns ray-trace from the other end
    // of the world or mix the new world's snapshots into the old world stream.
    LegacyPlugin.Frame queuedFrame = c.frame;
    PacketSendEvent copy = e.clone();
    // Preserve modifications made by earlier packet listeners, including changes that
    // PacketEvents has not serialized yet. The queue must own its buffer independently.
    if (e.needsReEncode() && e.getLastUsedWrapper() != null) {
      PacketWrapper<?> previous = e.getLastUsedWrapper();
      synchronized (previous.bufferLock) {
        Object old = previous.buffer;
        Object owned =
            com.github.retrooper.packetevents.netty.buffer.UnpooledByteBufAllocationHelper.buffer();
        try {
          previous.buffer = owned;
          previous.write();
          copy.cleanUp();
          copy.setByteBuf(owned);
        } catch (Throwable error) {
          com.github.retrooper.packetevents.netty.buffer.ByteBufHelper.release(owned);
          copy.cleanUp();
          c.failed = true;
          e.setCancelled(true);
          return;
        } finally {
          previous.buffer = old;
        }
      }
    }
    int reader =
        com.github.retrooper.packetevents.netty.buffer.ByteBufHelper.readerIndex(copy.getByteBuf());
    e.setCancelled(true);
    int bytes =
        com.github.retrooper.packetevents.netty.buffer.ByteBufHelper.readableBytes(
            copy.getByteBuf());
    if (c.pendingBytes.addAndGet(bytes) > 32L * 1024 * 1024) {
      c.pendingBytes.addAndGet(-bytes);
      copy.cleanUp();
      c.failed = true;
      return;
    }
    if (!c.work.submit(
        () -> {
          try {
            if (c.closed || c.failed) return;
            if (c.frame == null
                && (copy.getPacketType() == PacketType.Play.Server.CHUNK_DATA
                    || copy.getPacketType() == PacketType.Play.Server.MAP_CHUNK_BULK)) {
              long end = System.nanoTime() + 2_000_000_000L;
              while (c.frame == null && !c.closed && System.nanoTime() < end)
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
              if (c.frame == null) throw new IllegalStateException("No observer snapshot");
            }
            boolean chunk =
                copy.getPacketType() == PacketType.Play.Server.CHUNK_DATA
                    || copy.getPacketType() == PacketType.Play.Server.MAP_CHUNK_BULK;
            var frame = chunk && queuedFrame != null ? queuedFrame : c.frame;
            if (frame != null) {
              c.terrain.source = frame;
              c.terrain.camera(frame.x(), frame.y(), frame.z(), frame.range());
            }
            process(copy, c);
            if (!copy.isCancelled() && !c.closed && !c.failed) {
              if (copy.getLastUsedWrapper() != null) {
                // The decoded wrapper still points at the retained event buffer. Sending
                // it would hand that buffer to Netty, then cleanUp() would release it
                // before the event loop consumes it. Encode into a separately owned buffer.
                PacketWrapper<?> outgoing = copy.getLastUsedWrapper();
                outgoing.buffer = null;
                copy.getUser().sendPacketSilently(outgoing);
              } else {
                com.github.retrooper.packetevents.netty.buffer.ByteBufHelper.readerIndex(
                    copy.getByteBuf(), reader);
                copy.getUser().sendPacketSilently(copy.getFullBufferClone());
              }
            }
          } catch (Exception error) {
            plugin.fail(c, error);
          } finally {
            copy.cleanUp();
            c.pendingBytes.addAndGet(-bytes);
          }
        })) {
      copy.cleanUp();
      c.pendingBytes.addAndGet(-bytes);
      c.failed = true;
    }
  }

  private void process(PacketSendEvent e, LegacyPlugin.Connection c) {
    try {
      PacketType.Play.Server type = (PacketType.Play.Server) e.getPacketType();
      if (c.failed) {
        e.setCancelled(true);
        return;
      }
      if (type == PacketType.Play.Server.RESPAWN) {
        c.terrain.clear();
        c.world = null;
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
        c.terrain.accept(col, sky);
        packet.setColumn(
            c.terrain.classify(col.getX(), col.getZ(), col.isFullChunk(), col.getChunks()));
        e.markForReEncode(true);
        return;
      }
      if (type == PacketType.Play.Server.MAP_CHUNK_BULK) {
        WrapperPlayServerChunkDataBulk packet = new WrapperPlayServerChunkDataBulk(e);
        // Convert to individual sanitized columns; never forward original bulk bytes.
        e.setCancelled(true);
        for (int i = 0; i < packet.getX().length; i++) {
          c.terrain.accept(
              new Column(
                  packet.getX()[i],
                  packet.getZ()[i],
                  true,
                  packet.getChunks()[i],
                  new TileEntity[0],
                  packet.getBiomeData()[i]),
              hasSky(packet.getChunks()[i]));
        }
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
          Column masked = c.terrain.classify(col.getX(), col.getZ(), true, sections);
          e.getUser().sendPacketSilently(new WrapperPlayServerChunkData(masked));
        }
        return;
      }
      if (type == PacketType.Play.Server.BLOCK_CHANGE) {
        WrapperPlayServerBlockChange p = new WrapperPlayServerBlockChange(e);
        plugin.changed(c, p.getBlockPosition().getX() >> 4, p.getBlockPosition().getZ() >> 4);
        c.terrain.block(p.getBlockPosition(), p.getBlockId());
        e.setCancelled(true);
        return;
      }
      if (type == PacketType.Play.Server.MULTI_BLOCK_CHANGE) {
        for (WrapperPlayServerMultiBlockChange.EncodedBlock b :
            new WrapperPlayServerMultiBlockChange(e).getBlocks()) {
          plugin.changed(c, b.getX() >> 4, b.getZ() >> 4);
          c.terrain.block(new Vector3i(b.getX(), b.getY(), b.getZ()), b.getBlockId());
        }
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
        if (!c.ready || !c.terrain.visible(new WrapperPlayServerBlockAction(e).getBlockPosition()))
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
          c.terrain.block(new Vector3i(x + offset.getX(), y + offset.getY(), z + offset.getZ()), 0);
        p.setRecords(Collections.<Vector3i>emptyList());
        e.markForReEncode(true);
        return;
      }
      int id = entityId(type, e, c);
      if (id >= 0 && id != e.getUser().getEntityId() && !plugin.visible(c, id)) {
        c.suppressed.add(id);
        e.setCancelled(true);
      }
    } catch (Exception ex) {
      e.setCancelled(true);
      c.failed = true;
      plugin.getLogger().log(java.util.logging.Level.SEVERE, "Legacy packet privacy failure", ex);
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
            e.setCancelled(true);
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
    return id < 0 || id == e.getUser().getEntityId() || plugin.visible(c, id);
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
