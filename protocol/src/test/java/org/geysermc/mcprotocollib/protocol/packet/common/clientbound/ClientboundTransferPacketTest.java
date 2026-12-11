package org.geysermc.mcprotocollib.protocol.packet.common.clientbound;

import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.geysermc.mcprotocollib.protocol.packet.PacketTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClientboundTransferPacketTest extends PacketTest {
    @BeforeEach
    void setup() {
        setPackets(
            new ClientboundTransferPacket("localhost", 25565, Map.of()),
            new ClientboundTransferPacket("example.org", 25565, Map.of("flag", "", "label", "café & tea"))
        );
    }

    @Test
    void emptyPropertiesIncludeZeroCountAfterPort() {
        var buf = Unpooled.buffer();
        try {
            new ClientboundTransferPacket("localhost", 25565, Map.of()).serialize(buf);
            assertEquals("096c6f63616c686f7374ddc70100", ByteBufUtil.hexDump(buf));
        } finally {
            buf.release();
        }
    }
}
