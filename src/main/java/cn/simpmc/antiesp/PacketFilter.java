package cn.simpmc.antiesp;

import cn.simpmc.antiesp.core.BlockPos;
import cn.simpmc.antiesp.core.EntityPolicy;
import com.github.retrooper.packetevents.event.*;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import java.util.*;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/** Packet callbacks use only immutable settings and synchronized per-connection state. */
final class PacketFilter extends PacketListenerAbstract {
  private final AntiEspPlugin plugin;

  PacketFilter(AntiEspPlugin plugin) {
    super(PacketListenerPriority.HIGHEST);
    this.plugin = plugin;
  }

  @Override
  public void onUserLogin(UserLoginEvent e) {
    if (e.getUser().getUUID() != null) plugin.connection(e.getUser());
  }

  @Override
  public void onUserDisconnect(UserDisconnectEvent e) {
    if (e.getUser().getUUID() != null)
      plugin.viewers.computeIfPresent(
          e.getUser().getUUID(), (id, s) -> s.connection == e.getUser() ? null : s);
  }

  @Override
  public void onPacketSend(PacketSendEvent e) {
    if (e.isCancelled() || e.getUser() == null) return;
    UUID viewer = e.getUser().getUUID();
    if (viewer == null) return;
    if (!(e.getPacketType() instanceof PacketType.Play.Server)) return;
    ViewerState s = plugin.connection(e.getUser());
    synchronized (s) {
      try {
        var type = e.getPacketType();
        if (type == PacketType.Play.Server.PLAYER_INFO_UPDATE
            && plugin.skins() != null
            && plugin.skins().enabled()) {
          if (plugin.skins().rewrite(new WrapperPlayServerPlayerInfoUpdate(e)))
            e.markForReEncode(true);
          return;
        }
        if (type == PacketType.Play.Server.RESPAWN) {
          s.resetDimension();
          return;
        }
        if (type == PacketType.Play.Server.PARTICLE) {
          var particle = new WrapperPlayServerParticle(e);
          var position = particle.getPosition();
          var spread = particle.getOffset();
          if (s.world != null
              && plugin.entities.particleMayBelongToHidden(
                  viewer,
                  s.world,
                  position.x,
                  position.y,
                  position.z,
                  spread.x * 3.0,
                  spread.y * 3.0,
                  spread.z * 3.0,
                  s.packetInvisible)) {
            e.setCancelled(true);
            s.blockedEntities++;
            return;
          }
        }
        if (type == PacketType.Play.Server.UNLOAD_CHUNK) {
          var p = new WrapperPlayServerUnloadChunk(e);
          long key = BlockPos.chunkKey(p.getChunkX(), p.getChunkZ());
          s.pending.removeChunk(key);
          s.terrain.unload(key);
          s.invalidateBlocks();
          s.effects.removeIf(f -> f.pos().chunkKey() == key);
          return;
        }
        Settings config = plugin.settings;
        if (config.waypoints() && !s.bypass && type == PacketType.Play.Server.WAYPOINT) {
          e.setCancelled(true);
          s.blockedEntities++;
          return;
        }
        if (hiddenEntity(e, s, viewer)) {
          e.setCancelled(true);
          s.blockedEntities++;
          return;
        }
        if (config.blocks() && !s.bypass || isEffect(type)) blocks(e, s, config);
      } catch (Exception ex) {
        // Unknown codec failures cannot safely pass potentially private data through.
        e.setCancelled(true);
        s.overloaded = true;
        plugin
            .getLogger()
            .log(
                Level.SEVERE,
                "Packet protection failed for "
                    + viewer
                    + " / "
                    + e.getPacketType()
                    + "; disconnecting to resynchronize",
                ex);
      }
    }
  }

  private boolean hidden(ViewerState s, UUID viewer, int id) {
    VirtualPresentation virtual = s.virtual.get(id);
    if (virtual != null) {
      if (!s.bypass
          && plugin.settings.entities()
          && s.terrain.size() > 0
          && !s.terrain.visible(virtual.position())) virtual.hide(s.connection);
      return !virtual.sent;
    }
    EntityIndex.Info info = plugin.entities.byId.get(id);
    UUID target = info != null ? info.uuid() : s.knownEntities.get(id);
    if (viewer.equals(target)) return false;
    if (s.packetInvisible.contains(id)) return true;
    if (info == null) return target != null && s.suppressedSpawns.contains(target);
    return info.forcedHidden()
        || plugin.settings.entities() && !s.bypass && !s.allowed.contains(target);
  }

  private boolean hiddenEntity(PacketSendEvent e, ViewerState s, UUID viewer) {
    var t = e.getPacketType();
    int id = -1;
    if (t == PacketType.Play.Server.DESTROY_ENTITIES) {
      for (int removed : new WrapperPlayServerDestroyEntities(e).getEntityIds()) {
        UUID target = s.knownEntities.remove(removed);
        s.packetInvisible.remove(removed);
        s.presentationEntities.remove(removed);
        s.virtual.remove(removed);
        if (target != null && !plugin.entities.byUuid.containsKey(target))
          s.suppressedSpawns.remove(target);
      }
      return false;
    }
    if (t == PacketType.Play.Server.SPAWN_ENTITY) {
      var p = new WrapperPlayServerSpawnEntity(e);
      UUID target = p.getUUID().orElse(null);
      if (target != null) s.knownEntities.put(p.getEntityId(), target);
      s.packetInvisible.remove(p.getEntityId());
      s.presentationEntities.remove(p.getEntityId());
      EntityIndex.Info info = plugin.entities.byId.get(p.getEntityId());
      boolean packetOnlyPresentation =
          info == null
              && (EntityPolicy.safeUnknownPresentation(p.getEntityType())
                  || EntityPolicy.armorStand(p.getEntityType())
                      && plugin.decentHologram(p.getEntityId()));
      if (packetOnlyPresentation) {
        VirtualPresentation virtual = new VirtualPresentation(p);
        if (s.virtual.size() >= 4096 && !s.virtual.containsKey(p.getEntityId())) {
          s.overloaded = true;
          return true;
        }
        s.virtual.put(p.getEntityId(), virtual);
        s.presentationEntities.add(p.getEntityId());
        virtual.sent =
            s.ready
                && !s.awaitingWorld
                && (s.bypass
                    || !plugin.settings.entities()
                    || s.terrain.visible(virtual.position()));
        return !virtual.sent;
      }
      s.virtual.remove(p.getEntityId());
      if (!viewer.equals(target)
          && (!s.ready || info == null || hidden(s, viewer, p.getEntityId()))) {
        if (target != null) s.suppressedSpawns.add(target);
        return true;
      }
      return false;
    }
    if (t == PacketType.Play.Server.ENTITY_RELATIVE_MOVE)
      id = new WrapperPlayServerEntityRelativeMove(e).getEntityId();
    else if (t == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION)
      id = new WrapperPlayServerEntityRelativeMoveAndRotation(e).getEntityId();
    else if (t == PacketType.Play.Server.ENTITY_ROTATION)
      id = new WrapperPlayServerEntityRotation(e).getEntityId();
    else if (t == PacketType.Play.Server.ENTITY_HEAD_LOOK)
      id = new WrapperPlayServerEntityHeadLook(e).getEntityId();
    else if (t == PacketType.Play.Server.ENTITY_TELEPORT)
      id = new WrapperPlayServerEntityTeleport(e).getEntityId();
    else if (t == PacketType.Play.Server.ENTITY_POSITION_SYNC)
      id = new WrapperPlayServerEntityPositionSync(e).getId();
    else if (t == PacketType.Play.Server.ENTITY_VELOCITY)
      id = new WrapperPlayServerEntityVelocity(e).getEntityId();
    else if (t == PacketType.Play.Server.ENTITY_METADATA) {
      var p = new WrapperPlayServerEntityMetadata(e);
      id = p.getEntityId();
      for (var data : p.getEntityMetadata())
        if (data.getIndex() == 0 && data.getValue() instanceof Byte flags) {
          EntityIndex.Info info = plugin.entities.byId.get(id);
          if (EntityPolicy.invisibleFlag(flags)
              && !s.presentationEntities.contains(id)
              && (info == null || !info.presentation())) {
            UUID target = s.knownEntities.get(id);
            if (!viewer.equals(target) && id != e.getUser().getEntityId()) {
              s.packetInvisible.add(id);
              if (target != null) s.suppressedSpawns.add(target);
              e.getUser().sendPacketSilently(new WrapperPlayServerDestroyEntities(id));
            }
          } else s.packetInvisible.remove(id);
        }
    } else if (t == PacketType.Play.Server.ENTITY_EQUIPMENT)
      id = new WrapperPlayServerEntityEquipment(e).getEntityId();
    else if (t == PacketType.Play.Server.ENTITY_ANIMATION)
      id = new WrapperPlayServerEntityAnimation(e).getEntityId();
    else if (t == PacketType.Play.Server.ENTITY_STATUS)
      id = new WrapperPlayServerEntityStatus(e).getEntityId();
    else if (t == PacketType.Play.Server.ENTITY_EFFECT)
      id = new WrapperPlayServerEntityEffect(e).getEntityId();
    else if (t == PacketType.Play.Server.REMOVE_ENTITY_EFFECT)
      id = new WrapperPlayServerRemoveEntityEffect(e).getEntityId();
    else if (t == PacketType.Play.Server.HURT_ANIMATION)
      id = new WrapperPlayServerHurtAnimation(e).getEntityId();
    else if (t == PacketType.Play.Server.ENTITY_SOUND_EFFECT)
      id = new WrapperPlayServerEntitySoundEffect(e).getEntityId();
    else if (t == PacketType.Play.Server.UPDATE_ATTRIBUTES)
      id = new WrapperPlayServerUpdateAttributes(e).getEntityId();
    else if (t == PacketType.Play.Server.BLOCK_BREAK_ANIMATION)
      id = new WrapperPlayServerBlockBreakAnimation(e).getEntityId();
    else if (t == PacketType.Play.Server.SET_PASSENGERS) {
      var p = new WrapperPlayServerSetPassengers(e);
      if (hidden(s, viewer, p.getEntityId())) return true;
      // Keep other passengers rather than cancelling the vehicle's whole update.
      int[] filtered =
          Arrays.stream(p.getPassengers()).filter(v -> !hidden(s, viewer, v)).toArray();
      if (filtered.length != p.getPassengers().length) {
        p.setPassengers(filtered);
        e.markForReEncode(true);
      }
      return false;
    } else if (t == PacketType.Play.Server.ATTACH_ENTITY) {
      var p = new WrapperPlayServerAttachEntity(e);
      return hidden(s, viewer, p.getAttachedId()) || hidden(s, viewer, p.getHoldingId());
    } else if (t == PacketType.Play.Server.COLLECT_ITEM) {
      var p = new WrapperPlayServerCollectItem(e);
      return hidden(s, viewer, p.getCollectorEntityId())
          || hidden(s, viewer, p.getCollectedEntityId());
    } else if (t == PacketType.Play.Server.DAMAGE_EVENT) {
      var p = new WrapperPlayServerDamageEvent(e);
      if (hidden(s, viewer, p.getEntityId())) return true;
      // The cause/direct IDs are entity ID + 1 in this packet; preserve victim damage feedback.
      if (hidden(s, viewer, p.getSourceCauseId() - 1)
          || hidden(s, viewer, p.getSourceDirectId() - 1)) {
        p.setSourceCauseId(0);
        p.setSourceDirectId(0);
        p.setSourcePosition(null);
        e.markForReEncode(true);
      }
      return false;
    }
    if (id < 0) return false;
    VirtualPresentation virtual = s.virtual.get(id);
    if (virtual != null) {
      Object packet = e.getLastUsedWrapper();
      if (packet instanceof WrapperPlayServerEntityRelativeMove p)
        virtual.move(p.getDeltaX(), p.getDeltaY(), p.getDeltaZ());
      else if (packet instanceof WrapperPlayServerEntityRelativeMoveAndRotation p) {
        virtual.move(p.getDeltaX(), p.getDeltaY(), p.getDeltaZ());
        virtual.spawn.setYaw(p.getYaw());
        virtual.spawn.setPitch(p.getPitch());
      } else if (packet instanceof WrapperPlayServerEntityTeleport p) {
        virtual.spawn.setPosition(p.getPosition());
        virtual.spawn.setYaw(p.getYaw());
        virtual.spawn.setPitch(p.getPitch());
      } else if (packet instanceof WrapperPlayServerEntityPositionSync p) {
        virtual.spawn.setPosition(p.getValues().getPosition());
        virtual.spawn.setYaw(p.getValues().getYaw());
        virtual.spawn.setPitch(p.getValues().getPitch());
      } else if (packet instanceof WrapperPlayServerEntityMetadata p)
        for (var data : p.getEntityMetadata()) virtual.metadata.put(data.getIndex(), data);
      else if (packet instanceof WrapperPlayServerEntityEquipment p)
        virtual.equipment = new WrapperPlayServerEntityEquipment(id, List.copyOf(p.getEquipment()));
      else if (packet instanceof WrapperPlayServerEntityRotation p) {
        virtual.spawn.setYaw(p.getYaw());
        virtual.spawn.setPitch(p.getPitch());
      } else if (packet instanceof WrapperPlayServerEntityHeadLook p)
        virtual.spawn.setHeadYaw(p.getHeadYaw());
      else if (packet instanceof WrapperPlayServerEntityVelocity p)
        virtual.spawn.setVelocity(Optional.of(p.getVelocity()));
    }
    return hidden(s, viewer, id);
  }

  private void blocks(PacketSendEvent e, ViewerState s, Settings config) {
    var t = e.getPacketType();
    if (isEffect(t) && (!config.blocks() || s.bypass)) return;
    if (t == PacketType.Play.Server.CHUNK_DATA) {
      var p = new WrapperPlayServerChunkData(e);
      long key = BlockPos.chunkKey(p.getColumn().getX(), p.getColumn().getZ());
      if (!s.terrain.contains(key) && s.terrain.size() >= config.terrainLimit()) {
        s.overloaded = true;
        cancel(e, s);
        return;
      }
      s.pending.removeChunk(key);
      p.setColumn(s.terrain.mask(p.getColumn(), e.getUser().getMinWorldHeight()));
      s.terrain.light(p.getColumn().getX(), p.getColumn().getZ(), p.getLightData());
      p.setLightData(s.terrain.filteredLight(p.getColumn().getX(), p.getColumn().getZ()));
      e.markForReEncode(true);
      s.invalidateBlocks();
    } else if (t == PacketType.Play.Server.UPDATE_LIGHT) {
      var p = new WrapperPlayServerUpdateLight(e);
      s.terrain.light(p.getX(), p.getZ(), p.getLightData());
      var light = s.terrain.filteredLight(p.getX(), p.getZ());
      if (light == null) {
        cancel(e, s);
        return;
      }
      p.setLightData(light);
      e.markForReEncode(true);
    } else if (t == PacketType.Play.Server.BLOCK_CHANGE) {
      var p = new WrapperPlayServerBlockChange(e);
      BlockPos position = pos(p.getBlockPosition());
      s.terrain.block(position, p.getBlockId());
      if (immediatelyVisible(e, s, List.of(position))) {
        s.pending.remove(position);
        s.terrain.delivered(position);
        s.invalidateBlocks();
        s.immediateBlocks++;
        return;
      }
      s.queue(
          position,
          new ViewerState.Update(
              new WrapperPlayServerBlockChange(p.getBlockPosition(), p.getBlockId()), null));
      cancel(e, s);
    } else if (t == PacketType.Play.Server.MULTI_BLOCK_CHANGE) {
      var p = new WrapperPlayServerMultiBlockChange(e);
      var blocks = p.getBlocks();
      List<BlockPos> positions = new ArrayList<>(blocks.length);
      for (var block : blocks)
        positions.add(new BlockPos(block.getX(), block.getY(), block.getZ()));
      for (int i = 0; i < blocks.length; i++)
        s.terrain.block(positions.get(i), blocks[i].getBlockId());
      boolean allVisible =
          !positions.isEmpty() && positions.size() <= 4 && immediatelyVisible(e, s, positions);
      List<WrapperPlayServerMultiBlockChange.EncodedBlock> immediate = new ArrayList<>();
      for (int i = 0; i < blocks.length; i++) {
        BlockPos pos = positions.get(i);
        if (allVisible) {
          immediate.add(blocks[i]);
          s.pending.remove(pos);
          s.terrain.delivered(pos);
          continue;
        }
        // EncodedBlock accessors already return absolute world coordinates.
        var block = blocks[i];
        s.queue(
            pos,
            new ViewerState.Update(
                new WrapperPlayServerBlockChange(
                    new Vector3i(pos.x(), pos.y(), pos.z()), block.getBlockId()),
                null));
      }
      if (immediate.isEmpty()) cancel(e, s);
      else {
        if (immediate.size() != blocks.length) {
          p.setBlocks(immediate.toArray(WrapperPlayServerMultiBlockChange.EncodedBlock[]::new));
          e.markForReEncode(true);
          s.blockedBlocks++;
        }
        s.invalidateBlocks();
        s.immediateBlocks += immediate.size();
      }
    } else if (t == PacketType.Play.Server.BLOCK_ENTITY_DATA) {
      var p = new WrapperPlayServerBlockEntityData(e);
      BlockPos position = pos(p.getPosition());
      s.terrain.tile(
          position,
          new com.github.retrooper.packetevents.protocol.world.chunk.TileEntity(
              (byte) (((position.x() & 15) << 4) | (position.z() & 15)),
              (short) position.y(),
              p.getType(),
              p.getNBT()));
      if (!s.pending.contains(position) && immediatelyVisible(e, s, List.of(position))) {
        s.pending.remove(position);
        s.invalidateBlocks();
        s.immediateBlocks++;
        return;
      }
      s.queue(
          position,
          new ViewerState.Update(
              null,
              new WrapperPlayServerBlockEntityData(p.getPosition(), p.getType(), p.getNBT())));
      cancel(e, s);
    } else if (t == PacketType.Play.Server.BLOCK_ACTION) {
      var p = new WrapperPlayServerBlockAction(e);
      if (immediateEffect(e, s, pos(p.getBlockPosition()))) return;
      s.effect(
          pos(p.getBlockPosition()),
          new WrapperPlayServerBlockAction(
              p.getBlockPosition(), p.getActionId(), p.getActionData(), p.getBlockTypeId()));
      cancel(e, s);
    } else if (t == PacketType.Play.Server.BLOCK_BREAK_ANIMATION) {
      var p = new WrapperPlayServerBlockBreakAnimation(e);
      if (immediateEffect(e, s, pos(p.getBlockPosition()))) return;
      s.effect(
          pos(p.getBlockPosition()),
          new WrapperPlayServerBlockBreakAnimation(
              p.getEntityId(), p.getBlockPosition(), p.getDestroyStage()));
      cancel(e, s);
    } else if (t == PacketType.Play.Server.SOUND_EFFECT) {
      var p = new WrapperPlayServerSoundEffect(e);
      var v = p.getPosition();
      if (immediateEffect(e, s, pos(v.x, v.y, v.z))) return;
      s.effect(
          pos(v.x, v.y, v.z),
          new WrapperPlayServerSoundEffect(
              p.getSound(), p.getSoundCategory(), v, p.getVolume(), p.getPitch(), p.getSeed()));
      cancel(e, s);
    } else if (t == PacketType.Play.Server.PARTICLE) {
      var p = new WrapperPlayServerParticle(e);
      var v = p.getPosition();
      if (immediateEffect(e, s, pos(v.x, v.y, v.z))) return;
      s.effect(
          pos(v.x, v.y, v.z),
          new WrapperPlayServerParticle(
              p.getParticle(),
              p.isLongDistance(),
              v,
              p.getOffset(),
              p.getMaxSpeed(),
              p.getParticleCount(),
              p.isAlwaysShow()));
      cancel(e, s);
    } else if (t == PacketType.Play.Server.EFFECT) {
      var p = new WrapperPlayServerEffect(e);
      if (immediateEffect(e, s, pos(p.getPosition()))) return;
      s.effect(
          pos(p.getPosition()),
          new WrapperPlayServerEffect(
              p.getType(), p.getPosition(), p.getData(), p.isGlobalEvent()));
      cancel(e, s);
    }
  }

  private boolean immediateEffect(PacketSendEvent event, ViewerState state, BlockPos position) {
    if (!immediatelyVisible(event, state, List.of(position))) return false;
    state.immediateEffects++;
    return true;
  }

  private boolean immediatelyVisible(
      PacketSendEvent event, ViewerState state, List<BlockPos> positions) {
    if (!Bukkit.isPrimaryThread() || !state.ready || state.awaitingWorld) return false;
    Player viewer = Bukkit.getPlayer(event.getUser().getUUID());
    if (viewer == null || !viewer.isOnline() || !viewer.getWorld().getUID().equals(state.world))
      return false;
    long currentTick = plugin.tick;
    if (state.immediateCheckTick != currentTick) {
      state.immediateCheckTick = currentTick;
      state.immediateChecks = 0;
    }
    if (state.immediateChecks + positions.size() > 16) return false;
    Location eye = viewer.getEyeLocation();
    for (BlockPos position : positions) {
      double dx = eye.getX() - (position.x() + .5);
      double dy = eye.getY() - (position.y() + .5);
      double dz = eye.getZ() - (position.z() + .5);
      if (dx * dx + dy * dy + dz * dz > 100) return false;
    }
    state.immediateChecks += positions.size();
    Visibility visibility = new Visibility(viewer);
    for (BlockPos position : positions) if (!visibility.block(position)) return false;
    return true;
  }

  private static boolean isEffect(
      com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon t) {
    return t == PacketType.Play.Server.SOUND_EFFECT
        || t == PacketType.Play.Server.PARTICLE
        || t == PacketType.Play.Server.EFFECT;
  }

  private static BlockPos pos(double x, double y, double z) {
    return new BlockPos((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
  }

  private static BlockPos pos(Vector3i p) {
    return new BlockPos(p.getX(), p.getY(), p.getZ());
  }

  private static void cancel(PacketSendEvent e, ViewerState s) {
    e.setCancelled(true);
    s.blockedBlocks++;
  }
}
