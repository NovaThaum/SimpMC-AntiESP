package cn.simpmc.antiesp;

import cn.simpmc.antiesp.core.BlockPos;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChunkData;

/** Read-only access to the two leading coordinates of the supported chunk packet. */
final class ChunkHeader {
  private ChunkHeader() {}

  static long key(PacketSendEvent event) {
    // Respect upstream wrapper edits that have not yet been re-encoded into the buffer.
    if (event.getLastUsedWrapper() instanceof WrapperPlayServerChunkData chunk)
      return BlockPos.chunkKey(chunk.getColumn().getX(), chunk.getColumn().getZ());
    Object buffer = event.getByteBuf();
    int index = ByteBufHelper.readerIndex(buffer);
    try {
      int x = ByteBufHelper.readInt(buffer);
      int z = ByteBufHelper.readInt(buffer);
      return BlockPos.chunkKey(x, z);
    } finally {
      // Do not replace the event's last wrapper, touch payload bytes, or affect later listeners.
      ByteBufHelper.readerIndex(buffer, index);
    }
  }
}
