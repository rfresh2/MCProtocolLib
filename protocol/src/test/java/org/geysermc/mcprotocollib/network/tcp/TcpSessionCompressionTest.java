package org.geysermc.mcprotocollib.network.tcp;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.geysermc.mcprotocollib.protocol.MinecraftProtocol;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TcpSessionCompressionTest {
    @Test
    void roundTripAcrossCompressionChanges() {
        var session = new TcpClientSession("localhost", 25565, new MinecraftProtocol("Tester"), null);
        var channel = new EmbeddedChannel();
        session.setChannel(channel);
        var pipeline = channel.pipeline();
        pipeline.addLast(TcpPacketSizeDecoder.ID, new TcpPacketSizeDecoder(session));
        pipeline.addLast(TcpPacketSizeEncoder.ID, new TcpPacketSizeEncoder(session));
        try {
            session.enableInboundCompression(32, 3, false);
            assertNotNull(pipeline.get(TcpPacketSizeEncoder.ID));
            assertNull(pipeline.get(TcpPacketCompressionAndSizeEncoder.ID));
            session.enableOutboundCompression(32, 3);
            roundTrip(channel, 128);
            roundTrip(channel, 16);

            session.setCompressionThreshold(-1, 3, false);
            assertNull(pipeline.get(TcpPacketCompressionDecoder.ID));
            assertNotNull(pipeline.get(TcpPacketSizeEncoder.ID));
            roundTrip(channel, 128);

            session.setCompressionThreshold(64, 3, false);
            roundTrip(channel, 128);
            session.setCompressionThreshold(256, 3, false);
            roundTrip(channel, 128);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static void roundTrip(EmbeddedChannel channel, int length) {
        var packet = Unpooled.buffer().writeZero(length);
        try {
            assertTrue(channel.writeOutbound(packet.retainedDuplicate()));
            ByteBuf part;
            while ((part = channel.readOutbound()) != null) {
                channel.writeInbound(part);
            }
            var decoded = channel.<ByteBuf>readInbound();
            try {
                assertEquals(packet, decoded);
            } finally {
                decoded.release();
            }
        } finally {
            packet.release();
        }
    }
}
