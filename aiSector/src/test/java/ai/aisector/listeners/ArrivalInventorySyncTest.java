package ai.aisector.listeners;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class ArrivalInventorySyncTest {
    @Test
    void replacesInitialInventoryAndSlotWithOneAuthoritativeBundle() throws Exception {
        var channel = new EmbeddedChannel();
        try {
            var input = new ArrayList<>();
            channel.pipeline().addLast("packet_handler", new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext context, Object packet) {
                    input.add(packet);
                }
            });
            var sync = new ArrivalInventorySync(channel, Channel.class, TestBundle.class);
            var previousInventory = new ClientboundContainerSetContentPacket(List.of(18, 0, 18));
            var previousSlot = new ClientboundSetHeldSlotPacket(0);
            var otherPacket = "position";

            assertFalse(channel.writeOutbound(previousInventory));
            channel.writeOutbound(new TestBundle(List.of(previousSlot, otherPacket)));
            assertEquals(new TestBundle(List.of(otherPacket)), channel.readOutbound());
            assertNull(channel.readOutbound());
            channel.writeInbound(new ServerboundSetCarriedItemPacket(4));
            assertEquals(List.of(), input);

            var restoredInventory = new ClientboundContainerSetContentPacket(List.of(0, 36, 0));
            var restoredSlot = new ClientboundSetHeldSlotPacket(1);
            sync.publishInventory(() -> {
                channel.runPendingTasks();
                channel.writeOutbound(restoredSlot, restoredInventory);
                assertNull(channel.readOutbound());
            });
            channel.runPendingTasks();
            assertEquals(new TestBundle(List.of(restoredSlot, restoredInventory)), channel.readOutbound());
            assertNull(channel.readOutbound());

            var nextSlot = new ServerboundSetCarriedItemPacket(4);
            channel.writeInbound(nextSlot);
            assertEquals(List.of(nextSlot), input);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    public record TestBundle(Iterable<?> subPackets) {}

    private record ClientboundContainerSetContentPacket(List<Integer> hotbar) {}
    private record ClientboundSetHeldSlotPacket(int slot) {}
    private record ServerboundSetCarriedItemPacket(int slot) {}
}
