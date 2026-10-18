package cn.simpmc.antiesp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import cn.simpmc.antiesp.core.BlockPos;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.NettyManager;
import com.github.retrooper.packetevents.netty.buffer.ByteBufOperator;
import com.github.retrooper.packetevents.protocol.world.chunk.Column;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChunkData;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

class ChunkHeaderTest {
  @Test
  void readsOnlyCoordinatesWithoutChangingPayloadCursorOrEvent() {
    ByteBuffer buffer = ByteBuffer.allocate(40);
    buffer.putInt(123).putInt(-200).putInt(310).putLong(0x123456789abcdefL);
    byte[] before = buffer.array().clone();
    buffer.position(4);
    PacketSendEvent event = mock(PacketSendEvent.class);
    when(event.getByteBuf()).thenReturn(buffer);
    withBuffer(buffer, () -> assertEquals(BlockPos.chunkKey(-200, 310), ChunkHeader.key(event)));
    assertEquals(4, buffer.position());
    assertArrayEquals(before, buffer.array());
    verify(event, never()).setLastUsedWrapper(any());
    verify(event, never()).markForReEncode(anyBoolean());
    verify(event, never()).setCancelled(anyBoolean());
  }

  @Test
  void truncatedHeaderRestoresCursorEvenOnFailure() {
    ByteBuffer buffer = ByteBuffer.allocate(7);
    buffer.putInt(-1).position(0);
    PacketSendEvent event = mock(PacketSendEvent.class);
    when(event.getByteBuf()).thenReturn(buffer);
    withBuffer(
        buffer, () -> assertThrows(BufferUnderflowException.class, () -> ChunkHeader.key(event)));
    assertEquals(0, buffer.position());
  }

  @Test
  void upstreamWrapperCoordinatesTakePrecedenceAndWrapperIsPreserved() {
    PacketSendEvent event = mock(PacketSendEvent.class);
    WrapperPlayServerChunkData wrapper = mock(WrapperPlayServerChunkData.class);
    Column column = mock(Column.class);
    doReturn(wrapper).when(event).getLastUsedWrapper();
    when(wrapper.getColumn()).thenReturn(column);
    when(column.getX()).thenReturn(-12);
    when(column.getZ()).thenReturn(-34);
    assertEquals(BlockPos.chunkKey(-12, -34), ChunkHeader.key(event));
    verify(event, never()).getByteBuf();
    verify(event, never()).setLastUsedWrapper(any());
    verify(event, never()).markForReEncode(anyBoolean());
  }

  private void withBuffer(ByteBuffer buffer, Runnable action) {
    PacketEventsAPI<?> api = mock(PacketEventsAPI.class);
    NettyManager manager = mock(NettyManager.class);
    ByteBufOperator operator = mock(ByteBufOperator.class);
    when(api.getNettyManager()).thenReturn(manager);
    when(manager.getByteBufOperator()).thenReturn(operator);
    when(operator.readerIndex(buffer)).thenAnswer(call -> buffer.position());
    when(operator.readerIndex(eq(buffer), anyInt()))
        .thenAnswer(call -> buffer.position(call.getArgument(1)));
    when(operator.readInt(buffer)).thenAnswer(call -> buffer.getInt());
    try (var pe = mockStatic(PacketEvents.class)) {
      pe.when(PacketEvents::getAPI).thenReturn(api);
      action.run();
    }
    verify(operator, times(2)).readInt(buffer);
  }
}
