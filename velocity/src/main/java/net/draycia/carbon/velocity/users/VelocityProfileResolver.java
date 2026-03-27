/*
 * CarbonChat
 *
 * Copyright (c) 2024 Josua Parks (Vicarious)
 *                    Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package net.draycia.carbon.velocity.users;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.velocitypowered.api.proxy.ProxyServer;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.draycia.carbon.common.users.MojangProfileResolver;
import net.draycia.carbon.common.users.ProfileResolver;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.checkerframework.framework.qual.DefaultQualifier;

@Singleton
@DefaultQualifier(NonNull.class)
public class VelocityProfileResolver implements ProfileResolver {

    private static final int MINECRAFT_USERNAME_MAX_LENGTH = 16;
    private final ProxyServer proxyServer;
    private final MojangProfileResolver mojang;
    private final DiscordIdentityRegistry discordIdentities;

    @Inject
    public VelocityProfileResolver(
        final ProxyServer proxyServer,
        final MojangProfileResolver mojang,
        final DiscordIdentityRegistry discordIdentities
    ) {
        this.proxyServer = proxyServer;
        this.mojang = mojang;
        this.discordIdentities = discordIdentities;
    }

    @Override
    public CompletableFuture<@Nullable UUID> resolveUUID(final String username, final boolean cacheOnly) {
        final String normalizedInput = username.trim();
        if (normalizedInput.isBlank()) {
            return CompletableFuture.completedFuture(null);
        }

        final boolean explicitDiscordLookup = isExplicitDiscordLookup(normalizedInput);
        final @Nullable UUID discordIdentity = this.discordIdentities.resolveUuid(normalizedInput);
        if (explicitDiscordLookup) {
            return CompletableFuture.completedFuture(discordIdentity);
        }

        final var serverPlayer = this.proxyServer.getPlayer(normalizedInput);
        if (serverPlayer.isPresent()) {
            return CompletableFuture.completedFuture(serverPlayer.get().getUniqueId());
        }

        if (discordIdentity != null) {
            return CompletableFuture.completedFuture(discordIdentity);
        }

        if (!looksLikeMinecraftUsername(normalizedInput)) {
            return CompletableFuture.completedFuture(null);
        }

        return this.mojang.resolveUUID(normalizedInput, cacheOnly);
    }

    @Override
    public CompletableFuture<@Nullable String> resolveName(final UUID uuid, final boolean cacheOnly) {
        final @Nullable String discordName = this.discordIdentities.resolveName(uuid);
        if (discordName != null) {
            return CompletableFuture.completedFuture(discordName);
        }

        final var serverPlayer = this.proxyServer.getPlayer(uuid);

        return serverPlayer.map(player -> CompletableFuture.completedFuture(player.getUsername()))
            .orElseGet(() -> this.mojang.resolveName(uuid, cacheOnly));
    }

    @Override
    public void shutdown() {
        this.mojang.shutdown();
    }

    private static boolean looksLikeMinecraftUsername(final String username) {
        final int length = username.length();
        if (length < 1 || length > MINECRAFT_USERNAME_MAX_LENGTH) {
            return false;
        }

        for (int i = 0; i < length; i++) {
            final char current = username.charAt(i);
            if ((current >= 'a' && current <= 'z')
                || (current >= 'A' && current <= 'Z')
                || (current >= '0' && current <= '9')
                || current == '_') {
                continue;
            }
            return false;
        }
        return true;
    }

    private static boolean isExplicitDiscordLookup(final String input) {
        return input.startsWith("@")
            || input.startsWith("<@")
            || input.regionMatches(true, 0, "discord:", 0, "discord:".length())
            || input.regionMatches(true, 0, "discordid:", 0, "discordid:".length())
            || input.regionMatches(true, 0, "discord-id:", 0, "discord-id:".length())
            || input.regionMatches(true, 0, "discord_id:", 0, "discord_id:".length());
    }

}
