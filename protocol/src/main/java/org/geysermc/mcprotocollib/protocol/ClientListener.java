package org.geysermc.mcprotocollib.protocol;

import lombok.AllArgsConstructor;
import lombok.SneakyThrows;
import net.kyori.adventure.text.Component;
import org.geysermc.mcprotocollib.auth.GameProfile;
import org.geysermc.mcprotocollib.auth.SessionService;
import org.geysermc.mcprotocollib.network.BuiltinFlags;
import org.geysermc.mcprotocollib.network.ClientSession;
import org.geysermc.mcprotocollib.network.Session;
import org.geysermc.mcprotocollib.network.compression.CompressionConfig;
import org.geysermc.mcprotocollib.network.compression.ZlibCompression;
import org.geysermc.mcprotocollib.network.crypt.IVPair;
import org.geysermc.mcprotocollib.network.crypt.PublicPeerInfo;
import org.geysermc.mcprotocollib.network.crypt.SessionKeyExchange;
import org.geysermc.mcprotocollib.network.crypt.SessionKeys;
import org.geysermc.mcprotocollib.network.event.session.ConnectedEvent;
import org.geysermc.mcprotocollib.network.event.session.SessionAdapter;
import org.geysermc.mcprotocollib.network.packet.Packet;
import org.geysermc.mcprotocollib.network.tcp.TcpClientSession;
import org.geysermc.mcprotocollib.protocol.data.ProtocolState;
import org.geysermc.mcprotocollib.protocol.data.UnexpectedEncryptionException;
import org.geysermc.mcprotocollib.protocol.data.handshake.HandshakeIntent;
import org.geysermc.mcprotocollib.protocol.data.status.ServerStatusInfo;
import org.geysermc.mcprotocollib.protocol.data.status.handler.ServerInfoHandler;
import org.geysermc.mcprotocollib.protocol.data.status.handler.ServerPingTimeHandler;
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundDisconnectPacket;
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundKeepAlivePacket;
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundTransferPacket;
import org.geysermc.mcprotocollib.protocol.packet.common.serverbound.ServerboundKeepAlivePacket;
import org.geysermc.mcprotocollib.protocol.packet.configuration.clientbound.ClientboundFinishConfigurationPacket;
import org.geysermc.mcprotocollib.protocol.packet.configuration.clientbound.ClientboundSelectKnownPacks;
import org.geysermc.mcprotocollib.protocol.packet.configuration.serverbound.ServerboundFinishConfigurationPacket;
import org.geysermc.mcprotocollib.protocol.packet.configuration.serverbound.ServerboundSelectKnownPacks;
import org.geysermc.mcprotocollib.protocol.packet.handshake.serverbound.ClientIntentionPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundStartConfigurationPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundConfigurationAcknowledgedPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.ConnectionOptionsPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.clientbound.ClientboundApplyOptionsPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.clientbound.ClientboundKeyPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.clientbound.ClientboundSetupCompressionPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.clientbound.ClientboundLoginDisconnectPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.clientbound.ClientboundLoginFinishedPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.serverbound.ServerboundHelloPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.serverbound.ServerboundKeyPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.serverbound.ServerboundLoginAcknowledgedPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.serverbound.ServerboundOptionsAppliedPacket;
import org.geysermc.mcprotocollib.protocol.packet.ping.clientbound.ClientboundPongResponsePacket;
import org.geysermc.mcprotocollib.protocol.packet.ping.serverbound.ServerboundPingRequestPacket;
import org.geysermc.mcprotocollib.protocol.packet.status.clientbound.ClientboundStatusResponsePacket;
import org.geysermc.mcprotocollib.protocol.packet.status.serverbound.ServerboundStatusRequestPacket;
import org.jspecify.annotations.Nullable;

import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.Objects;

/**
 * Handles making initial login and status requests for clients.
 */
@AllArgsConstructor
public class ClientListener extends SessionAdapter {
    private final ProtocolState targetState;
    private final boolean transferring;

    private @Nullable SessionKeys pendingSessionKeys;
    private @Nullable IVPair pendingIVSeeds;
    private @Nullable CompressionConfig pendingCompression;

    @SneakyThrows
    @Override
    public void packetReceived(Session session, Packet packet) {
        MinecraftProtocol protocol = session.getPacketProtocol();
        if (protocol.getInboundState() == ProtocolState.LOGIN) {
            if (packet instanceof ClientboundKeyPacket keyPacket) {
                GameProfile profile = session.getFlag(MinecraftConstants.PROFILE_KEY);
                String accessToken = session.getFlag(MinecraftConstants.ACCESS_TOKEN_KEY);

                if ((profile == null || accessToken == null) && keyPacket.isShouldAuthenticate()) {
                    throw new UnexpectedEncryptionException();
                }

                String clientName = profile.getName();
                int protocolVersion = session.getPacketProtocol().getCodec().getProtocolVersion();
                SessionKeyExchange sessionKeyExchange = SessionKeyExchange.createClientSide(clientName, protocolVersion, keyPacket.getSalt(), keyPacket.isShouldAuthenticate());
                PublicPeerInfo serverInfo = new PublicPeerInfo(keyPacket.getServerKey(), keyPacket.getServerId());
                SessionKeys sessionKeys = sessionKeyExchange.createSessionKeys(serverInfo);
                byte[] signature = sessionKeys.computeIntegrityDigest();
                this.pendingIVSeeds = new IVPair(signature);

                SessionService sessionService = session.getFlag(MinecraftConstants.SESSION_SERVICE_KEY, new SessionService());

                // TODO: Add generic error, disabled multiplayer and banned from playing online errors
                try {
                    if (keyPacket.isShouldAuthenticate()) {
                        sessionService.joinServer(Objects.requireNonNull(profile, "final shouldAuthenticate changed value?"), Objects.requireNonNull(accessToken, "accessToken is required to join server"), sessionKeys.computeKeysAuthenticationDigest());
                    }
                } catch (IOException e) {
                    session.disconnect(Component.translatable("disconnect.loginFailedInfo", Component.text(e.getMessage())), e);
                    return;
                }

                this.pendingSessionKeys = sessionKeys;
                session.send(new ServerboundKeyPacket(sessionKeys.peerInfoB().publicKey(), signature));
                session.enableEncryption(key);
            } else if (packet instanceof ClientboundLoginFinishedPacket loginFinishedPacket) {
                session.switchInboundState(ProtocolState.CONFIGURATION);
                session.send(new ServerboundLoginAcknowledgedPacket());
                applyPendingSettings(session, loginFinishedPacket);
                session.switchOutboundState(ProtocolState.CONFIGURATION);
            } else if (packet instanceof ClientboundLoginDisconnectPacket loginDisconnectPacket) {
                session.disconnect(loginDisconnectPacket.getReason());
            } else if (packet instanceof ClientboundSetupCompressionPacket setupCompressionPacket) {
                int threshold = setupCompressionPacket.getThreshold();
                if (threshold >= 0) {
                    pendingCompression = new CompressionConfig(threshold, new ZlibCompression(), shouldValidateDecompression);
                }
            } else if (packet instanceof ClientboundApplyOptionsPacket applyOptionsPacket) {
                checkPendingSettings(applyOptionsPacket);
                session.send(ServerboundOptionsAppliedPacket.INSTANCE, () -> applyPendingSettings(session, applyOptionsPacket));
            }
        } else if (protocol.getInboundState() == ProtocolState.STATUS) {
            if (packet instanceof ClientboundStatusResponsePacket statusResponsePacket) {
                ServerStatusInfo info = statusResponsePacket.parseInfo();
                ServerInfoHandler handler = session.getFlag(MinecraftConstants.SERVER_INFO_HANDLER_KEY);
                if (handler != null) {
                    handler.handle(session, info);
                }

                session.send(new ServerboundPingRequestPacket(System.currentTimeMillis()));
            } else if (packet instanceof ClientboundPongResponsePacket pongResponsePacket) {
                long time = System.currentTimeMillis() - pongResponsePacket.getPingTime();
                ServerPingTimeHandler handler = session.getFlag(MinecraftConstants.SERVER_PING_TIME_HANDLER_KEY);
                if (handler != null) {
                    handler.handle(session, time);
                }

                session.disconnect(Component.translatable("multiplayer.status.finished"));
            }
        } else if (protocol.getInboundState() == ProtocolState.GAME) {
            if (packet instanceof ClientboundKeepAlivePacket keepAlivePacket && session.getFlag(MinecraftConstants.AUTOMATIC_KEEP_ALIVE_MANAGEMENT, true)) {
                session.send(new ServerboundKeepAlivePacket(keepAlivePacket.getPingId()));
            } else if (packet instanceof ClientboundDisconnectPacket disconnectPacket) {
                session.disconnect(disconnectPacket.getReason());
            } else if (packet instanceof ClientboundStartConfigurationPacket) {
                session.switchInboundState(ProtocolState.CONFIGURATION);
                session.send(new ServerboundConfigurationAcknowledgedPacket());
                session.switchOutboundState(ProtocolState.CONFIGURATION);
            } else if (packet instanceof ClientboundTransferPacket transferPacket) {
                if (session.getFlag(MinecraftConstants.FOLLOW_TRANSFERS, true)) {
//                    TcpClientSession newSession = new TcpClientSession(transferPacket.getHost(), transferPacket.getPort(), session.getPacketProtocol(), ((TcpClientSession) session).getTcpManager());
//                    newSession.setFlags(session.getFlags());
//                    session.disconnect(Component.translatable("disconnect.transfer"));
//                    newSession.connect(true, true);
                    TcpClientSession newSession = new TcpClientSession(
                        InetSocketAddress.createUnresolved(transferPacket.getHostString(), transferPacket.getPort()),
                        session.getPacketProtocol(),
                        session.getPacketHandlerExecutor(),
                        session.getLocalAddress(),
                        ((ClientSession) session).getProxy()
                    );
                    newSession.setFlags(session.getFlags());
                    session.disconnect(Component.translatable("disconnect.transfer"));
                    newSession.connect(true, true);
                }
            }
        } else if (protocol.getInboundState() == ProtocolState.CONFIGURATION) {
            if (packet instanceof ClientboundFinishConfigurationPacket) {
                session.switchInboundState(ProtocolState.GAME);
                session.send(ServerboundFinishConfigurationPacket.INSTANCE);
                session.switchOutboundState(ProtocolState.GAME);
            } else if (packet instanceof ClientboundSelectKnownPacks) {
                if (session.getFlag(MinecraftConstants.SEND_BLANK_KNOWN_PACKS_RESPONSE, true)) {
                    session.send(new ServerboundSelectKnownPacks(Collections.emptyList()));
                }
            } else if (packet instanceof ClientboundTransferPacket transferPacket) {
                if (session.getFlag(MinecraftConstants.FOLLOW_TRANSFERS, true)) {
//                    TcpClientSession newSession = new TcpClientSession(transferPacket.getHost(), transferPacket.getPort(), session.getPacketProtocol(), ((TcpClientSession) session).getTcpManager());
//                    newSession.setFlags(session.getFlags());
//                    session.disconnect(Component.translatable("disconnect.transfer"));
//                    newSession.connect(true, true);
                    ClientNetworkSession newSession = new ClientNetworkSession(
                        InetSocketAddress.createUnresolved(transferPacket.getHostString(), transferPacket.getPort()),
                        session.getPacketProtocol(),
                        session.getPacketHandlerExecutor(),
                        session.getLocalAddress(),
                        ((ClientSession) session).getProxy()
                    );
                    newSession.setFlags(session.getFlags());
                    session.disconnect(Component.translatable("disconnect.transfer"));
                    newSession.connect(true, true);
                }
            }
        }
    }

    @Override
    public void connected(Session session) {
        MinecraftProtocol protocol = session.getPacketProtocol();
        ClientIntentionPacket intention = new ClientIntentionPacket(protocol.getCodec().getProtocolVersion(), session.getHost(), session.getPort(), switch (targetState) {
            case LOGIN -> transferring ? HandshakeIntent.TRANSFER : HandshakeIntent.LOGIN;
            case STATUS -> HandshakeIntent.STATUS;
            default -> throw new IllegalStateException("Unexpected value: " + targetState);
        });
        session.switchInboundState(this.targetState);
        session.send(intention);
        session.switchOutboundState(this.targetState);
        switch (this.targetState) {
            case LOGIN -> {
                GameProfile profile = Objects.requireNonNull(session.getFlag(MinecraftConstants.PROFILE_KEY), "PROFILE_KEY required for ServerboundHelloPacket");
                session.send(new ServerboundHelloPacket(Objects.requireNonNull(profile.getName(), "GameProfile requires name for ServerboundHelloPacket"),
                    Objects.requireNonNull(profile.getId(), "GameProfile requires name for ServerboundHelloPacket")));
            }
            case STATUS -> session.send(new ServerboundStatusRequestPacket());
            default -> throw new IllegalStateException("Unexpected value: " + targetState);
        }
    }
}
