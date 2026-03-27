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
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.draycia.carbon.common.DataDirectory;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.checkerframework.framework.qual.DefaultQualifier;

@Singleton
@DefaultQualifier(NonNull.class)
public final class DiscordIdentityRegistry {

    private final Path path;
    private final Logger logger;
    private volatile Snapshot snapshot = Snapshot.empty();
    private volatile long lastModified = Long.MIN_VALUE;

    @Inject
    public DiscordIdentityRegistry(final @DataDirectory Path dataDirectory, final Logger logger) {
        this.path = dataDirectory.resolveSibling("carbon-discord-bridge").resolve("discord-identities.tsv");
        this.logger = logger;
    }

    public @Nullable UUID resolveUuid(final String alias) {
        final String normalized = normalizeLookupKey(alias);
        if (normalized.isBlank()) {
            return null;
        }
        return this.snapshot().byAlias().get(normalized);
    }

    public @Nullable String resolveName(final UUID uuid) {
        final @Nullable Entry entry = this.snapshot().byUuid().get(uuid);
        return entry == null ? null : entry.username();
    }

    private Snapshot snapshot() {
        long modified = Long.MIN_VALUE;
        if (Files.exists(this.path)) {
            try {
                modified = Files.getLastModifiedTime(this.path).toMillis();
            } catch (final IOException e) {
                this.logger.warn("Failed to stat Discord identity registry {}", this.path, e);
                return this.snapshot;
            }
        }

        if (modified == this.lastModified) {
            return this.snapshot;
        }

        synchronized (this) {
            long currentModified = Long.MIN_VALUE;
            if (Files.exists(this.path)) {
                try {
                    currentModified = Files.getLastModifiedTime(this.path).toMillis();
                } catch (final IOException e) {
                    this.logger.warn("Failed to stat Discord identity registry {}", this.path, e);
                    return this.snapshot;
                }
            }
            if (currentModified == this.lastModified) {
                return this.snapshot;
            }

            this.snapshot = this.loadSnapshot();
            this.lastModified = currentModified;
            return this.snapshot;
        }
    }

    private Snapshot loadSnapshot() {
        if (!Files.exists(this.path)) {
            return Snapshot.empty();
        }

        final List<String> lines;
        try {
            lines = Files.readAllLines(this.path, StandardCharsets.UTF_8);
        } catch (final IOException e) {
            this.logger.warn("Failed to read Discord identity registry {}", this.path, e);
            return Snapshot.empty();
        }

        final Map<String, UUID> byAlias = new HashMap<>();
        final Set<String> ambiguousAliases = new HashSet<>();
        final Map<UUID, Entry> byUuid = new HashMap<>();
        for (final String line : lines) {
            if (line == null || line.isBlank() || line.startsWith("#")) {
                continue;
            }

            final String[] parts = line.split("\t", -1);
            if (parts.length < 5) {
                this.logger.warn("Skipping malformed Discord identity entry in {}", this.path);
                continue;
            }

            try {
                final UUID uuid = UUID.fromString(parts[0]);
                final String discordId = decode(parts[1]);
                final String username = decode(parts[2]).trim();
                final String displayName = decode(parts[3]).trim();
                final long updatedAt = Long.parseLong(parts[4]);
                if (username.isBlank()) {
                    continue;
                }

                final Entry existing = byUuid.get(uuid);
                final Entry parsed = new Entry(uuid, discordId, username, displayName, updatedAt);
                if (existing != null && existing.updatedAt() > parsed.updatedAt()) {
                    continue;
                }

                byUuid.put(uuid, parsed);
                registerAlias(byAlias, ambiguousAliases, username, uuid);
                registerAlias(byAlias, ambiguousAliases, displayName, uuid);
                registerAlias(byAlias, ambiguousAliases, discordId, uuid);
                registerAlias(byAlias, ambiguousAliases, "discordid:" + discordId, uuid);
                registerAlias(byAlias, ambiguousAliases, "discord-id:" + discordId, uuid);
                registerAlias(byAlias, ambiguousAliases, "discord_id:" + discordId, uuid);
            } catch (final Exception e) {
                this.logger.warn("Skipping malformed Discord identity entry in {}", this.path, e);
            }
        }

        return new Snapshot(Map.copyOf(byAlias), Map.copyOf(byUuid));
    }

    private static void registerAlias(
        final Map<String, UUID> byAlias,
        final Set<String> ambiguousAliases,
        final String alias,
        final UUID uuid
    ) {
        final String normalized = normalizeLookupKey(alias);
        if (normalized.isBlank() || ambiguousAliases.contains(normalized)) {
            return;
        }

        final @Nullable UUID existing = byAlias.putIfAbsent(normalized, uuid);
        if (existing != null && !existing.equals(uuid)) {
            byAlias.remove(normalized);
            ambiguousAliases.add(normalized);
        }
    }

    static String normalizeLookupKey(final String username) {
        String normalized = username == null ? "" : username.trim();
        if (normalized.startsWith("<@") && normalized.endsWith(">") && normalized.length() > 3) {
            normalized = normalized.substring(2, normalized.length() - 1).trim();
            if (normalized.startsWith("!")) {
                normalized = normalized.substring(1).trim();
            }
        }
        if (normalized.regionMatches(true, 0, "discord:", 0, "discord:".length())) {
            normalized = normalized.substring("discord:".length()).trim();
        }
        if (normalized.regionMatches(true, 0, "discordid:", 0, "discordid:".length())) {
            normalized = normalized.substring("discordid:".length()).trim();
        }
        if (normalized.regionMatches(true, 0, "discord-id:", 0, "discord-id:".length())) {
            normalized = normalized.substring("discord-id:".length()).trim();
        }
        if (normalized.regionMatches(true, 0, "discord_id:", 0, "discord_id:".length())) {
            normalized = normalized.substring("discord_id:".length()).trim();
        }
        if (normalized.startsWith("@")) {
            normalized = normalized.substring(1).trim();
        }
        return normalized.toLowerCase(java.util.Locale.ROOT);
    }

    private static String decode(final String value) {
        return URLDecoder.decode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private record Entry(UUID uuid, String discordId, String username, String displayName, long updatedAt) {
    }

    private record Snapshot(Map<String, UUID> byAlias, Map<UUID, Entry> byUuid) {
        private static Snapshot empty() {
            return new Snapshot(Map.of(), Map.of());
        }
    }
}
