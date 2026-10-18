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
        if (type == PacketType.Play.Server.RESPAWN) {
          s.resetDimension();
          return;
        }
        if (type == PacketType.Play.Server.UNLOAD_CHUNK) {
          var p = new WrapperPlayServerUnloadChunk(e);
          long key = BlockPos.chunkKey(p.getChunkX(), p.getChunkZ());
          s.pending.removeChunk(key);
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
    EntityIndex.Info info = plugin.entities.byId.get(id);
    UUID target = info != null ? info.uuid() : s.knownEntities.get(id);
    if (viewer.equals(target)) return false;
    if (s.packetInvisible.contains(id)) return true;
    if (info == null) return target != null && s.suppressedSpawns.contains(target);
    return info.forcedHidden()
        || info.player()
            && !info.npc()
            && plugin.settings.players()
            && !s.bypass
            && !s.allowed.contains(target);
  }

  private boolean hiddenEntity(PacketSendEvent e, ViewerState s, UUID viewer) {
    var t = e.getPacketType();
    int id = -1;
    if (t == PacketType.Play.Server.DESTROY_ENTITIES) {
      for (int removed : new WrapperPlayServerDestroyEntities(e).getEntityIds()) {
        UUID target = s.knownEntities.remove(removed);
        s.packetInvisible.remove(removed);
        s.presentationEntities.remove(removed);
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
          info == null && (EntityPolicy.safeUnknownPresentation(p.getEntityType())
              || EntityPolicy.armorStand(p.getEntityType())
                  && plugin.decentHologram(p.getEntityId()));
      if (packetOnlyPresentation && target != null) s.suppressedSpawns.remove(target);
      if (target != null
          && !target.equals(viewer)
          && (!s.ready || (!packetOnlyPresentation && info == null) || hidden(s, viewer, p.getEntityId()))) {
        s.suppressedSpawns.add(target);
        return true;
      }
      if (packetOnlyPresentation) s.presentationEntities.add(p.getEntityId());
      return false;
    }
    if (t == PacketType.Play.Server.PLAYER_INFO_UPDATE) {
      var p = new WrapperPlayServerPlayerInfoUpdate(e);
      var entries =
          p.getEntries().stream()
              .filter(
                  entry -> {
                    UUID id2 = entry.getProfileId();
                    if (viewer.equals(id2)) return true;
                    EntityIndex.Info info = plugin.entities.byUuid.get(id2);
                    boolean spectator =
                        p.getActions()
                                .contains(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_GAME_MODE)
                            && entry.getGameMode()
                                == com.github.retrooper.packetevents.protocol.player.GameMode
                                    .SPECTATOR;
                    boolean block = spectator || info != null && info.forcedHidden();
                    if (block) s.suppressedSpawns.add(id2);
                    return !block;
                  })
              .toList();
      if (entries.isEmpty()) return true;
      if (entries.size() != p.getEntries().size()) {
        p.setEntries(entries);
        e.markForReEncode(true);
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
    return id >= 0 && hidden(s, viewer, id);
  }

  private void blocks(PacketSendEvent e, ViewerState s, Settings config) {
    var t = e.getPacketType();
    if (isEffect(t) && (!config.blocks() || s.bypass)) return;
    if (t == PacketType.Play.Server.CHUNK_DATA) {
      s.pending.removeChunk(ChunkHeader.key(e));
      s.invalidateBlocks();
    } else if (t == PacketType.Play.Server.BLOCK_CHANGE) {
      var p = new WrapperPlayServerBlockChange(e);
      BlockPos position = pos(p.getBlockPosition());
      if (s.recentOwnChange(position, System.nanoTime())
          || immediatelyVisible(e, s, List.of(position))) {
        s.pending.remove(position);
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
      long now = System.nanoTime();
      boolean[] own = new boolean[blocks.length];
      boolean containsOwn = false;
      for (int i = 0; i < blocks.length; i++) {
        own[i] = s.recentOwnChange(positions.get(i), now);
        containsOwn |= own[i];
      }
      // The placer's feedback never waits for a ray trace of unrelated entries in the batch.
      boolean allVisible = !containsOwn && !positions.isEmpty() && positions.size() <= 4
          && immediatelyVisible(e, s, positions);
      List<WrapperPlayServerMultiBlockChange.EncodedBlock> immediate = new ArrayList<>();
      for (int i = 0; i < blocks.length; i++) {
        BlockPos pos = positions.get(i);
        if (own[i] || allVisible) {
          immediate.add(blocks[i]);
          s.pending.remove(pos);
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
      if (s.recentOwnChange(position, System.nanoTime())
          || !s.pending.contains(position) && immediatelyVisible(e, s, List.of(position))) {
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
