package org.geysermc.mcprotocollib.auth;

import lombok.Getter;
import lombok.Setter;
import org.geysermc.mcprotocollib.auth.util.HTTPUtils;
import org.geysermc.mcprotocollib.auth.util.UUIDUtils;
import org.geysermc.mcprotocollib.network.ProxyInfo;
import org.geysermc.mcprotocollib.network.crypt.SessionKeys;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Service used for session-related queries.
 */
@Setter
@Getter
public class SessionService {
    private static final URI JOIN_ENDPOINT = URI.create("https://sessionserver.mojang.com/session/minecraft/join");
    private static final String HAS_JOINED_ENDPOINT = "https://sessionserver.mojang.com/session/minecraft/hasJoined?username=%s&serverId=%s";
    private static final String PROFILE_ENDPOINT = "https://sessionserver.mojang.com/session/minecraft/profile/%s?unsigned=false";
    private ProxyInfo proxy;

    /**
     * Joins a server.
     *
     * @param profile Profile to join the server with.
     * @param authenticationToken Authentication token to join the server with.
     * @param serverId Authentication digest from {@link SessionKeys#computeKeysAuthenticationDigest()}.
     * @throws IOException If an error occurs while making the request.
     */
    public void joinServer(GameProfile profile, String authenticationToken, String serverId) throws IOException {
        JoinServerRequest request = new JoinServerRequest(authenticationToken, Objects.requireNonNull(profile.getId(), "GameProfile must have a UUID to join server"), serverId);
        HTTPUtils.makeRequest(this.getProxy(), JOIN_ENDPOINT, request, null);
    }

    /**
     * Gets the profile of the given user if they are currently logged in to the given server.
     *
     * @param name Name of the user to get the profile of.
     * @param serverId Authentication digest from {@link SessionKeys#computeKeysAuthenticationDigest()}.
     * @return The profile of the given user, or null if they are not logged in to the given server.
     * @throws IOException If an error occurs while making the request.
     */
    public @Nullable GameProfile getProfileByServer(String name, String serverId) throws IOException {
        URI hasJoinedUri = URI.create(String.format(HAS_JOINED_ENDPOINT, URLEncoder.encode(name, StandardCharsets.UTF_8), URLEncoder.encode(serverId, StandardCharsets.UTF_8)));
        HasJoinedResponse response = HTTPUtils.makeRequest(this.getProxy(), hasJoinedUri, null, HasJoinedResponse.class);
        if (response != null && response.id != null) {
            GameProfile result = new GameProfile(response.id, name);
            result.setProperties(response.properties);
            return result;
        } else {
            return null;
        }
    }

    /**
     * Fills in the properties of a profile.
     *
     * @param profile Profile to fill in the properties of.
     * @throws IOException If the property lookup fails.
     */
    public void fillProfileProperties(GameProfile profile) throws IOException {
        if (profile.getId() == null) {
            return;
        }

        URI profileUri = URI.create(String.format(PROFILE_ENDPOINT, UUIDUtils.convertToNoDashes(profile.getId())));
        MinecraftProfileResponse response = HTTPUtils.makeRequest(this.getProxy(), profileUri, null, MinecraftProfileResponse.class);
        if (response == null) {
            throw new IllegalStateException("Couldn't fetch profile properties for " + profile + " as the profile does not exist.");
        }

        profile.setProperties(response.properties);
    }

    @Override
    public String toString() {
        return "SessionService{}";
    }

    private record JoinServerRequest(String accessToken, UUID selectedProfile, String serverId) {
    }

    private static class HasJoinedResponse {
        public @Nullable UUID id;
        public @Nullable List<GameProfile.Property> properties;
    }

    private static class MinecraftProfileResponse {
        public @Nullable UUID id;
        public @Nullable String name;
        public @Nullable List<GameProfile.Property> properties;
    }
}
