/*
 * ClickPortals
 * Copyright (C) 2026 ikafly144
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
package net.sabafly.clickportals.sound;

import io.papermc.paper.math.Position;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.sabafly.clickportals.aetheryte.Aetheryte;
import net.sabafly.clickportals.aetheryte.AetheryteRegistry;
import net.sabafly.clickportals.sound.SoundsConfig.CachedAmbient;
import net.sabafly.clickportals.sound.SoundsConfig.ResolvedAmbient;
import net.sabafly.clickportals.sound.SoundsConfig.ResolvedSound;
import net.sabafly.clickportals.sound.SoundsConfig.ResolvedSounds;
import net.sabafly.clickportals.sound.SoundsConfig.SoundsSection;
import net.sabafly.clickportals.variation.AetheryteVariation;
import net.sabafly.clickportals.variation.VariationRegistry;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Folia-safe service for resolving and playing global/per-variation event sounds and
 * periodic spatial ambient sounds around placed Aetherytes (#77).
 */
public final class SoundService {

    private static final long AMBIENT_POLL_TICKS = 5L;
    private static final long AMBIENT_POLL_MILLIS = AMBIENT_POLL_TICKS * 50L;
    private static final double MAX_AMBIENT_SCAN_RANGE = SoundsConfig.AmbientSoundSection.MAX_RANGE;

    record AmbientCooldownKey(UUID playerId, UUID aetheryteId) {
    }

    private record AmbientCacheSnapshot(
            SoundsSection globalSounds,
            Map<String, AetheryteVariation> variationsRef,
            CachedAmbient globalAmbient,
            CachedAmbient fallbackAmbient,
            Map<String, CachedAmbient> byVariation,
            double maxConfiguredRange
    ) {
        @SuppressWarnings("ReferenceEquality")
        boolean matches(final SoundsSection global, final Map<String, AetheryteVariation> variations) {
            return this.variationsRef == variations
                    && this.globalSounds.equals(global);
        }

        CachedAmbient resolve(final @Nullable String variationId, final VariationRegistry variationRegistry) {
            if (variationId == null || variationId.isBlank()) {
                return globalAmbient;
            }
            final CachedAmbient exact = byVariation.get(variationId);
            if (exact != null) {
                return exact;
            }
            final String normalized = Aetheryte.normalizeVariation(variationId);
            final CachedAmbient normalizedHit = byVariation.get(normalized);
            if (normalizedHit != null) {
                return normalizedHit;
            }
            // Trigger VariationRegistry fallback warning for unknown variation IDs
            variationRegistry.getOrDefault(variationId);
            return fallbackAmbient;
        }
    }

    private final @Nullable Plugin plugin;
    private final Supplier<SoundsSection> globalSoundsSupplier;
    private final VariationRegistry variationRegistry;
    private final AetheryteRegistry registry;
    private final Logger logger;
    private final boolean playbackEnabled;
    private final Set<String> warnedInvalidKeys = ConcurrentHashMap.newKeySet();
    private final Map<AmbientCooldownKey, Long> lastAmbientPlayTick = new ConcurrentHashMap<>();
    private final AtomicLong tickCounter = new AtomicLong(0L);
    private final AtomicLong taskGeneration = new AtomicLong(0L);
    private final AtomicReference<@Nullable ScheduledTask> ambientTaskRef = new AtomicReference<>();
    private volatile @Nullable AmbientCacheSnapshot ambientCache;

    /**
     * Creates a live {@link SoundService} bound to the owning plugin.
     */
    public SoundService(
            final Plugin plugin,
            final Supplier<SoundsSection> globalSoundsSupplier,
            final VariationRegistry variationRegistry,
            final AetheryteRegistry registry
    ) {
        this(plugin, globalSoundsSupplier, variationRegistry, registry, plugin.getSLF4JLogger(), true);
    }

    SoundService(
            final @Nullable Plugin plugin,
            final Supplier<SoundsSection> globalSoundsSupplier,
            final VariationRegistry variationRegistry,
            final AetheryteRegistry registry,
            final Logger logger,
            final boolean playbackEnabled
    ) {
        this.plugin = plugin;
        this.globalSoundsSupplier = globalSoundsSupplier;
        this.variationRegistry = variationRegistry;
        this.registry = registry;
        this.logger = logger;
        this.playbackEnabled = playbackEnabled;
    }

    /**
     * Returns a non-playing {@link SoundService} suitable for headless unit tests that do not test sound playback.
     */
    public static SoundService noop() {
        return new SoundService(
                null,
                SoundsSection::defaults,
                VariationRegistry.defaults(),
                new AetheryteRegistry(),
                LoggerFactory.getLogger(SoundService.class),
                false
        );
    }

    /**
     * Resolves all event and ambient sounds for the given variation ID against the current global config.
     */
    public ResolvedSounds resolveVariationSounds(final @Nullable String variationId) {
        final SoundsSection global = globalSoundsSupplier.get();
        if (variationId == null || variationId.isBlank()) {
            return SoundsSection.inherit().resolve(global);
        }
        final AetheryteVariation variation = variationRegistry.getOrDefault(variationId);
        return variation.sounds().resolve(global);
    }

    /**
     * Resolves a single event sound for the given variation ID against the current global config.
     */
    public ResolvedSound resolveEventSound(final SoundEventType eventType, final @Nullable String variationId) {
        return resolveVariationSounds(variationId).forEvent(eventType);
    }

    /**
     * Resolves ambient sound settings for the given variation ID against the current global config.
     */
    public ResolvedAmbient resolveAmbientSound(final @Nullable String variationId) {
        return getAmbientCache().resolve(variationId, variationRegistry).resolved();
    }

    /**
     * Plays an event sound directly to {@code player} if enabled and configured with a valid key.
     */
    public void playToPlayer(
            final Player player,
            final SoundEventType eventType,
            final @Nullable String variationId
    ) {
        if (!playbackEnabled || !player.isOnline()) {
            return;
        }
        final ResolvedSound resolved = resolveEventSound(eventType, variationId);
        final Sound adventureSound = toAdventureSound(resolved, "event:" + eventType.name() + ":" + variationId);
        if (adventureSound == null) {
            return;
        }
        playSafely(() -> player.playSound(adventureSound));
    }

    /**
     * Plays the {@link SoundEventType#ERROR} sound directly to {@code player}.
     */
    public void playError(final Player player, final @Nullable String variationId) {
        playToPlayer(player, SoundEventType.ERROR, variationId);
    }

    /**
     * Plays an event sound in the world at {@code location} if enabled and configured with a valid key.
     */
    public void playAtLocation(
            final Location location,
            final SoundEventType eventType,
            final @Nullable String variationId
    ) {
        if (!playbackEnabled) {
            return;
        }
        final World world = location.getWorld();
        if (world == null) {
            return;
        }
        final ResolvedSound resolved = resolveEventSound(eventType, variationId);
        final Sound adventureSound = toAdventureSound(resolved, "event:" + eventType.name() + ":" + variationId);
        if (adventureSound == null) {
            return;
        }
        final Position pos = Position.fine(location.getX(), location.getY(), location.getZ());
        playSafely(() -> world.playSound(adventureSound, pos));
    }

    /**
     * Starts or restarts the periodic Folia-safe ambient sound scanner task.
     */
    public void startAmbientTask() {
        stopAmbientTask();
        if (!playbackEnabled || plugin == null) {
            return;
        }
        final long generation = taskGeneration.incrementAndGet();
        tickCounter.set(0L);
        final ScheduledTask task = plugin.getServer().getAsyncScheduler().runAtFixedRate(
                plugin,
                scheduled -> tickAmbient(generation),
                AMBIENT_POLL_MILLIS,
                AMBIENT_POLL_MILLIS,
                TimeUnit.MILLISECONDS
        );
        ambientTaskRef.set(task);
    }

    /**
     * Stops the periodic ambient sound scanner task and clears ambient cooldown state.
     */
    public void stopAmbientTask() {
        taskGeneration.incrementAndGet();
        final ScheduledTask existing = ambientTaskRef.getAndSet(null);
        if (existing != null) {
            existing.cancel();
        }
        lastAmbientPlayTick.clear();
    }

    /**
     * Clears cached warning, ambient resolution, and cooldown state after configuration or variation reload.
     */
    public void reload() {
        warnedInvalidKeys.clear();
        lastAmbientPlayTick.clear();
        ambientCache = null;
    }

    private AmbientCacheSnapshot getAmbientCache() {
        final SoundsSection global = globalSoundsSupplier.get();
        final Map<String, AetheryteVariation> variations = variationRegistry.all();
        final AmbientCacheSnapshot existing = ambientCache;
        if (existing != null && existing.matches(global, variations)) {
            return existing;
        }
        final AmbientCacheSnapshot rebuilt = buildAmbientCache(global, variations);
        ambientCache = rebuilt;
        return rebuilt;
    }

    private static AmbientCacheSnapshot buildAmbientCache(
            final SoundsSection global,
            final Map<String, AetheryteVariation> variations
    ) {
        double max = 0.0;
        final CachedAmbient globalAmbient = CachedAmbient.from(
                SoundsSection.inherit().ambient().resolve(global.ambient())
        );
        if (globalAmbient.playable()) {
            max = Math.max(max, globalAmbient.resolved().range());
        }
        final Map<String, CachedAmbient> byVariation = new HashMap<>(variations.size() * 2);
        for (final Map.Entry<String, AetheryteVariation> entry : variations.entrySet()) {
            final CachedAmbient cached = CachedAmbient.from(
                    entry.getValue().sounds().ambient().resolve(global.ambient())
            );
            byVariation.put(entry.getKey(), cached);
            if (cached.playable()) {
                max = Math.max(max, cached.resolved().range());
            }
        }
        final Map<String, CachedAmbient> immutableByVariation = Map.copyOf(byVariation);
        final CachedAmbient fallbackAmbient = immutableByVariation.getOrDefault(
                Aetheryte.DEFAULT_VARIATION,
                globalAmbient
        );
        return new AmbientCacheSnapshot(
                global,
                variations,
                globalAmbient,
                fallbackAmbient,
                immutableByVariation,
                Math.min(max, MAX_AMBIENT_SCAN_RANGE)
        );
    }

    private void tickAmbient(final long generation) {
        tickAmbient(generation, Bukkit::getOnlinePlayers, SoundService::isPlayerOnline);
    }

    void tickAmbient(
            final long generation,
            final Supplier<? extends Collection<? extends Player>> onlinePlayersSupplier,
            final Predicate<UUID> onlineChecker
    ) {
        if (!playbackEnabled || plugin == null || taskGeneration.get() != generation) {
            return;
        }
        final long currentTick = tickCounter.addAndGet(AMBIENT_POLL_TICKS);
        final boolean shouldPrune = currentTick % 200L == 0L;
        if (registry.getAll().isEmpty()) {
            if (shouldPrune) {
                pruneAmbientCooldowns(currentTick, onlineChecker);
            }
            return;
        }
        final double maxRange = maxConfiguredAmbientRange();
        if (maxRange <= 0.0) {
            if (shouldPrune) {
                pruneAmbientCooldowns(currentTick, onlineChecker);
            }
            return;
        }
        final int chunkRadius = computeChunkRadius(maxRange);

        for (final Player player : onlinePlayersSupplier.get()) {
            if (taskGeneration.get() != generation) {
                return;
            }
            if (!shouldScheduleAmbientForPlayer(player)) {
                continue;
            }
            player.getScheduler().run(plugin, scheduled -> playAmbientForPlayer(player, chunkRadius, currentTick, generation), null);
        }
        if (shouldPrune) {
            pruneAmbientCooldowns(currentTick, onlineChecker);
        }
    }

    boolean shouldScheduleAmbientForPlayer(final Player player) {
        if (!player.isOnline()) {
            return false;
        }
        final World world = player.getWorld();
        if (world == null) {
            return false;
        }
        return !registry.getByWorld(world.getUID()).isEmpty();
    }

    void playAmbientForPlayer(
            final Player player,
            final int chunkRadius,
            final long currentTick,
            final long generation
    ) {
        if (taskGeneration.get() != generation || !player.isOnline() || !player.isValid()) {
            return;
        }
        final Location playerLoc = player.getLocation();
        if (playerLoc == null) {
            return;
        }
        final World world = playerLoc.getWorld();
        if (world == null) {
            return;
        }
        final UUID worldId = world.getUID();
        final List<Aetheryte> worldEntries = registry.getByWorld(worldId);
        if (worldEntries.isEmpty()) {
            return;
        }
        final AmbientCacheSnapshot cache = getAmbientCache();
        final UUID playerId = player.getUniqueId();
        final double playerX = playerLoc.getX();
        final double playerY = playerLoc.getY();
        final double playerZ = playerLoc.getZ();

        final long chunkDiameter = 2L * chunkRadius + 1L;
        final long chunkCount = chunkDiameter * chunkDiameter;

        if (worldEntries.size() < chunkCount) {
            for (final Aetheryte aetheryte : worldEntries) {
                if (taskGeneration.get() != generation) {
                    return;
                }
                tryPlayAmbientForAetheryte(player, playerId, playerX, playerY, playerZ, aetheryte, cache, currentTick, generation);
            }
            return;
        }

        final int centerChunkX = playerLoc.getBlockX() >> 4;
        final int centerChunkZ = playerLoc.getBlockZ() >> 4;

        for (int cx = centerChunkX - chunkRadius; cx <= centerChunkX + chunkRadius; cx++) {
            for (int cz = centerChunkZ - chunkRadius; cz <= centerChunkZ + chunkRadius; cz++) {
                final List<Aetheryte> chunkEntries = registry.getByChunk(worldId, cx, cz);
                if (chunkEntries.isEmpty()) {
                    continue;
                }
                for (final Aetheryte aetheryte : chunkEntries) {
                    if (taskGeneration.get() != generation) {
                        return;
                    }
                    tryPlayAmbientForAetheryte(player, playerId, playerX, playerY, playerZ, aetheryte, cache, currentTick, generation);
                }
            }
        }
    }

    private void tryPlayAmbientForAetheryte(
            final Player player,
            final UUID playerId,
            final double playerX,
            final double playerY,
            final double playerZ,
            final Aetheryte aetheryte,
            final AmbientCacheSnapshot cache,
            final long currentTick,
            final long generation
    ) {
        final CachedAmbient ambient = cache.resolve(aetheryte.variation(), variationRegistry);
        if (!ambient.playable()) {
            return;
        }
        final Key key = ambient.soundKey();
        if (key == null) {
            return;
        }
        final double effectiveRange = ambient.effectiveRange();
        final double ax = aetheryte.blockX() + 0.5;
        final double ay = aetheryte.blockY() + 0.5;
        final double az = aetheryte.blockZ() + 0.5;
        final double dx = playerX - ax;
        final double dy = playerY - ay;
        final double dz = playerZ - az;
        final double distSq = dx * dx + dy * dy + dz * dz;
        if (distSq > effectiveRange * effectiveRange) {
            return;
        }

        final AmbientCooldownKey cooldownKey = new AmbientCooldownKey(playerId, aetheryte.id());
        final Long lastTick = lastAmbientPlayTick.get(cooldownKey);
        final ResolvedAmbient resolved = ambient.resolved();
        if (!shouldPlayAmbient(currentTick, lastTick, resolved.intervalTicks(), distSq, effectiveRange)) {
            return;
        }
        if (taskGeneration.get() != generation) {
            return;
        }
        lastAmbientPlayTick.put(cooldownKey, currentTick);
        final Sound sound = Sound.sound(key, Sound.Source.BLOCK, resolved.volume(), resolved.pitch());
        playSafely(() -> player.playSound(sound, ax, ay, az));
    }

    private static boolean isPlayerOnline(final UUID playerId) {
        final Player player = Bukkit.getPlayer(playerId);
        return player != null && player.isOnline();
    }

    void recordAmbientCooldownForTest(final UUID playerId, final UUID aetheryteId, final long tick) {
        lastAmbientPlayTick.put(new AmbientCooldownKey(playerId, aetheryteId), tick);
    }

    int ambientCooldownCacheSize() {
        return lastAmbientPlayTick.size();
    }

    boolean hasAmbientCooldownEntry(final UUID playerId, final UUID aetheryteId) {
        return lastAmbientPlayTick.containsKey(new AmbientCooldownKey(playerId, aetheryteId));
    }

    void pruneAmbientCooldowns(
            final long currentTick,
            final Predicate<UUID> onlineChecker
    ) {
        if (lastAmbientPlayTick.isEmpty()) {
            return;
        }
        final AmbientCacheSnapshot cache = getAmbientCache();
        lastAmbientPlayTick.entrySet().removeIf(entry -> {
            final AmbientCooldownKey key = entry.getKey();
            if (!onlineChecker.test(key.playerId())) {
                return true;
            }
            final var aetheryteOpt = registry.getById(key.aetheryteId());
            if (aetheryteOpt.isEmpty()) {
                return true;
            }
            final CachedAmbient resolved = cache.resolve(aetheryteOpt.get().variation(), variationRegistry);
            if (!resolved.playable()) {
                return true;
            }
            final long lastTick = entry.getValue();
            return currentTick - lastTick >= resolved.resolved().intervalTicks();
        });
    }

    double maxConfiguredAmbientRange() {
        return getAmbientCache().maxConfiguredRange();
    }

    static int computeChunkRadius(final double maxRange) {
        if (maxRange <= 0.0) {
            return 0;
        }
        return ((int) Math.ceil(maxRange) >> 4) + 1;
    }

    static boolean shouldPlayAmbient(
            final long currentTick,
            final @Nullable Long lastPlayedTick,
            final int intervalTicks,
            final double distanceSq,
            final double range
    ) {
        if (range <= 0.0 || intervalTicks <= 0 || distanceSq > range * range) {
            return false;
        }
        if (lastPlayedTick == null) {
            return true;
        }
        return currentTick - lastPlayedTick >= intervalTicks;
    }

    @Nullable
    Sound toAdventureSound(final ResolvedSound resolved, final String context) {
        if (!resolved.isEnabled()) {
            return null;
        }
        final Key key = resolvePlayableKey(resolved.sound(), context);
        if (key == null) {
            return null;
        }
        return Sound.sound(key, Sound.Source.BLOCK, resolved.volume(), resolved.pitch());
    }

    private @Nullable Key resolvePlayableKey(final String rawSound, final String context) {
        final Key key = SoundsConfig.parseSoundKey(rawSound);
        if (key == null && SoundsConfig.isMalformedKey(rawSound)) {
            if (warnedInvalidKeys.add(context + "=" + rawSound)) {
                logger.warn("Skipping invalid sound key '{}' for {}", rawSound, context);
            }
        }
        return key;
    }

    private void playSafely(final Runnable action) {
        try {
            action.run();
        } catch (final Throwable t) {
            logger.debug("Ignoring sound playback failure in headless/stubbed environment", t);
        }
    }
}
