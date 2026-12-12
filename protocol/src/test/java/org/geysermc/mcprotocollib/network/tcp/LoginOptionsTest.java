package org.geysermc.mcprotocollib.network.tcp;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.geysermc.mcprotocollib.network.crypt.IVPair;
import org.geysermc.mcprotocollib.network.crypt.PublicPeerInfo;
import org.geysermc.mcprotocollib.network.crypt.SessionCommonInfo;
import org.geysermc.mcprotocollib.network.crypt.SessionKeyExchange;
import org.geysermc.mcprotocollib.protocol.MinecraftProtocol;
import org.geysermc.mcprotocollib.protocol.data.ProtocolState;
import org.geysermc.mcprotocollib.protocol.packet.login.serverbound.ServerboundLoginAcknowledgedPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.serverbound.ServerboundOptionsAppliedPacket;
import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.SecureRandom;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class LoginOptionsTest {
    @Test
    void commonInfoIncludesBigEndianProtocolVersion() throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
        new SessionCommonInfo(778, 123L, true).addToDigest(mac);
        // Independent HMAC over int32(778) + '+' + int64(123) + '+' + 0x01.
        assertEquals("2a5b9b18aa6f2da43d5085f93eef9f7c69d4447073048e9ce903e28a543ed60b",
            HexFormat.of().formatHex(mac.doFinal()));
    }

    @Test
    void acknowledgementsUsePreviousSettings() throws Exception {
        var client = new TcpClientSession("localhost", 0, new MinecraftProtocol(), null);
        var server = new TcpServerSession("localhost", 0, new MinecraftProtocol(),
            new TcpServer("localhost", 0, MinecraftProtocol::new, null));
        var outbound = channel(client);
        var inbound = channel(server);
        try {
            var exchange = new SessionKeyExchange.ServerSideFactory(new SecureRandom(), 0)
                .createServerSide(inbound.id(), "", 778, true);
            var peer = SessionKeyExchange.createClientSide("Player", 778, exchange.commonInfo().salt(), true);
            var clientKeys = peer.createSessionKeys(new PublicPeerInfo(exchange.publicKey(), ""));
            var serverKeys = exchange.createSessionKeys(new PublicPeerInfo(peer.publicKey(), "Player"));
            assertArrayEquals(clientKeys.computeIntegrityDigest(), serverKeys.computeIntegrityDigest());
            assertEquals(clientKeys.computeKeysAuthenticationDigest(), serverKeys.computeKeysAuthenticationDigest());

            client.getPacketProtocol().setOutboundState(ProtocolState.LOGIN);
            outbound.pipeline().addBefore(outbound.pipeline().context(client).name(), TcpPacketCodec.ID, new TcpPacketCodec(client, true));
            client.send(ServerboundOptionsAppliedPacket.INSTANCE, future -> client.enableEncryption(clientKeys));
            assertArrayEquals(new byte[]{1, 5}, drain(outbound));

            var ivs = new IVPair(serverKeys.computeIntegrityDigest());
            var cipher = Cipher.getInstance("AES/CFB8/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, serverKeys.streamBToA(), ivs.clientToServer());
            client.send(new ServerboundLoginAcknowledgedPacket(), future -> client.setCompressionThreshold(8, -1, false));
            var ack = drain(outbound);
            assertArrayEquals(cipher.update(new byte[]{1, 3}), ack);
            outbound.pipeline().remove(TcpPacketCodec.ID);

            // Match the client's stream position, then exercise the reverse installation order.
            server.setCompressionThreshold(8, -1, true);
            server.enableEncryption(serverKeys, "via-decrypt", "via-encrypt");
            assertNotNull(inbound.pipeline().get("via-decrypt"));
            assertNotNull(inbound.pipeline().get("via-encrypt"));
            server.setCompressionThreshold(-1, -1, true);
            assertTrue(inbound.writeInbound(Unpooled.wrappedBuffer(ack)));
            assertArrayEquals(new byte[]{3}, read(inbound.readInbound()));
            server.setCompressionThreshold(8, -1, true);
            transfer(outbound, inbound, new byte[128]);
            transfer(inbound, outbound, new byte[]{7, 8});
            transfer(inbound, outbound, new byte[64]);
        } finally {
            outbound.finishAndReleaseAll();
            inbound.finishAndReleaseAll();
        }
    }

    @Test
    void translatedConnectionEnablesEachDirectionSeparately() throws Exception {
        var client = new TcpClientSession("localhost", 0, new MinecraftProtocol(), null);
        var peer = new TcpClientSession("localhost", 0, new MinecraftProtocol(), null);
        var local = channel(client);
        var remote = channel(peer);
        try {
            var key = new SecretKeySpec(new byte[16], "AES");
            var iv = new IvParameterSpec(key.getEncoded());
            var decrypt = Cipher.getInstance("AES/CFB8/NoPadding");
            decrypt.init(Cipher.DECRYPT_MODE, key, iv);
            var encrypt = Cipher.getInstance("AES/CFB8/NoPadding");
            encrypt.init(Cipher.ENCRYPT_MODE, key, iv);

            peer.setCompressionThreshold(16, 3, false);
            peer.enableEncryption(key, "via-decrypt", "via-encrypt");
            assertNotNull(remote.pipeline().get("via-decrypt"));
            assertNotNull(remote.pipeline().get("via-encrypt"));

            client.enableInboundEncryption(decrypt);
            client.enableInboundCompression(16, 3, false);
            transfer(remote, local, new byte[128]);
            client.getPacketProtocol().setOutboundState(ProtocolState.LOGIN);
            local.pipeline().addBefore(local.pipeline().context(client).name(), TcpPacketCodec.ID, new TcpPacketCodec(client, true));
            client.send(ServerboundOptionsAppliedPacket.INSTANCE);
            local.pipeline().remove(TcpPacketCodec.ID);
            assertArrayEquals(new byte[]{1, 5}, drain(local));

            client.enableOutboundEncryption(encrypt);
            client.enableOutboundCompression(16, 3);
            transfer(local, remote, new byte[128]);
            transfer(remote, local, new byte[]{1, 2});
        } finally {
            local.finishAndReleaseAll();
            remote.finishAndReleaseAll();
        }
    }

    private static EmbeddedChannel channel(TcpSession session) {
        session.getPacketProtocol().setInboundState(ProtocolState.LOGIN);
        var channel = new EmbeddedChannel(session);
        var sessionName = channel.pipeline().context(session).name();
        channel.pipeline().addBefore(sessionName, TcpPacketSizeDecoder.ID, new TcpPacketSizeDecoder(session));
        channel.pipeline().addBefore(sessionName, TcpPacketSizeEncoder.ID, new TcpPacketSizeEncoder(session));
        return channel;
    }

    private static void transfer(EmbeddedChannel from, EmbeddedChannel to, byte[] payload) {
        assertTrue(from.writeOutbound(Unpooled.wrappedBuffer(payload)));
        assertTrue(to.writeInbound(Unpooled.wrappedBuffer(drain(from))));
        assertArrayEquals(payload, read(to.readInbound()));
    }

    private static byte[] drain(EmbeddedChannel channel) {
        var bytes = Unpooled.buffer();
        ByteBuf part;
        while ((part = channel.readOutbound()) != null) {
            bytes.writeBytes(part);
            part.release();
        }
        return read(bytes);
    }

    private static byte[] read(ByteBuf buf) {
        try {
            return ByteBufUtil.getBytes(buf);
        } finally {
            buf.release();
        }
    }
}
