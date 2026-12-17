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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.sabafly.clickportals.aetheryte.Aetheryte;
import net.sabafly.clickportals.aetheryte.AetheryteRegistry;
import net.sabafly.clickportals.sound.SoundsConfig.AmbientSoundSection;
import net.sabafly.clickportals.sound.SoundsConfig.ResolvedAmbient;
import net.sabafly.clickportals.sound.SoundsConfig.ResolvedSound;
import net.sabafly.clickportals.sound.SoundsConfig.SoundEntry;
import net.sabafly.clickportals.sound.SoundsConfig.SoundsSection;
import net.sabafly.clickportals.variation.AetheryteVariation;
import net.sabafly.clickportals.variation.VariationRegistry;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

class SoundServiceTest {

    @Test
    void parseSoundKeyNormalizesAndRejectsEmptyOrInvalidKeys() {
        assertThat(SoundsConfig.parseSoundKey("block.beacon.activate")).isEqualTo(Key.key("minecraft", "block.beacon.activate"));
        assertThat(SoundsConfig.parseSoundKey("custom:portal.hum")).isEqualTo(Key.key("custom", "portal.hum"));
        assertThat(SoundsConfig.parseSoundKey("none")).isNull();
        assertThat(SoundsConfig.parseSoundKey("  ")).isNull();
        assertThat(SoundsConfig.parseSoundKey("INVALID KEY WITH SPACES!")).isNull();
        assertThat(SoundsConfig.isMalformedKey("INVALID KEY WITH SPACES!")).isTrue();
        assertThat(SoundsConfig.isMalformedKey("none")).isFalse();
    }

    @Test
    void resolvesGlobalDefaultsAndPartialVariationOverrides() {
        final SoundsSection customSounds = new SoundsSection(
                new SoundEntry("custom:place_crystal", null, 1.8f),
                new SoundEntry("none", null, null),
                SoundEntry.inherit(),
                new SoundEntry("", 0.0f, null),
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                new AmbientSoundSection(null, "custom:ambient_hum", 0.4f, null, 20.0, null)
        );
        final AetheryteVariation base = AetheryteVariation.defaultVariation();
        final AetheryteVariation crystal = new AetheryteVariation(
                base.displayName(),
                base.item(),
                base.recipe(),
                base.model(),
                base.hitbox(),
                base.teleport(),
                base.placement(),
                base.limit(),
                base.warp(),
                base.bettermodel(),
                customSounds
        );
        final VariationRegistry variations = new VariationRegistry(
                Map.of(Aetheryte.DEFAULT_VARIATION, base, "crystal", crystal),
                mock(Logger.class)
        );
        final SoundService service = new SoundService(
                null,
                SoundsSection::defaults,
                variations,
                new AetheryteRegistry(),
                mock(Logger.class),
                true
        );

        final ResolvedSound crystalPlace = service.resolveEventSound(SoundEventType.PLACE, "crystal");
        assertThat(crystalPlace.sound()).isEqualTo("custom:place_crystal");
        assertThat(crystalPlace.volume()).isEqualTo(1.0f);
        assertThat(crystalPlace.pitch()).isEqualTo(1.8f);
        assertThat(crystalPlace.isEnabled()).isTrue();

        final ResolvedSound crystalDestroy = service.resolveEventSound(SoundEventType.DESTROY, "crystal");
        assertThat(crystalDestroy.isEnabled()).isFalse();

        final ResolvedSound crystalCastStart = service.resolveEventSound(SoundEventType.WARP_CAST_START, "crystal");
        assertThat(crystalCastStart.isEnabled()).isFalse();

        final ResolvedSound crystalInteract = service.resolveEventSound(SoundEventType.INTERACT, "crystal");
        assertThat(crystalInteract).isEqualTo(SoundsSection.defaults().resolveGlobal().interact());

        final ResolvedAmbient crystalAmbient = service.resolveAmbientSound("crystal");
        assertThat(crystalAmbient.enabled()).isTrue();
        assertThat(crystalAmbient.sound()).isEqualTo("custom:ambient_hum");
        assertThat(crystalAmbient.volume()).isEqualTo(0.4f);
        assertThat(crystalAmbient.pitch()).isEqualTo(AmbientSoundSection.DEFAULT_PITCH);
        assertThat(crystalAmbient.range()).isEqualTo(20.0);
        assertThat(crystalAmbient.intervalTicks()).isEqualTo(AmbientSoundSection.DEFAULT_INTERVAL_TICKS);
        assertThat(crystalAmbient.isPlayable()).isTrue();
    }

    @Test
    void validationClampsPitchAndFallsBackOnInvalidValues() {
        final Logger logger = mock(Logger.class);
        final SoundsSection invalidGlobal = new SoundsSection(
                new SoundEntry("BAD KEY!", -1.0f, 5.0f),
                SoundEntry.inherit(),
                SoundEntry.of("minecraft:block.bell.use", 0.5f, -0.5f),
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                new AmbientSoundSection(true, "BAD AMBIENT!", -0.2f, 3.0f, -4.0, 0)
        );

        final SoundsSection validated = invalidGlobal.validatedGlobal(logger);
        assertThat(validated.place().sound()).isEqualTo("minecraft:block.beacon.activate");
        assertThat(validated.place().volume()).isEqualTo(1.0f);
        assertThat(validated.place().pitch()).isEqualTo(2.0f);
        assertThat(validated.interact().pitch()).isEqualTo(1.0f);
        assertThat(validated.destroy()).isEqualTo(SoundsSection.defaults().destroy());

        assertThat(validated.ambient().sound()).isEqualTo(AmbientSoundSection.DEFAULT_SOUND);
        assertThat(validated.ambient().volume()).isEqualTo(AmbientSoundSection.DEFAULT_VOLUME);
        assertThat(validated.ambient().pitch()).isEqualTo(2.0f);
        assertThat(validated.ambient().range()).isEqualTo(AmbientSoundSection.DEFAULT_RANGE);
        assertThat(validated.ambient().intervalTicks()).isEqualTo(AmbientSoundSection.DEFAULT_INTERVAL_TICKS);

        verify(logger).warn(
                "Invalid sound key '{}' at {}; falling back to {}",
                "BAD KEY!",
                "sounds.place",
                "minecraft:block.beacon.activate"
        );
    }

    @Test
    void ambientHelpersEvaluateDistanceChunkRadiusAndIntervals() {
        assertThat(SoundService.computeChunkRadius(0.0)).isZero();
        assertThat(SoundService.computeChunkRadius(12.0)).isEqualTo(1);
        assertThat(SoundService.computeChunkRadius(24.0)).isEqualTo(2);

        assertThat(SoundService.shouldPlayAmbient(5L, null, 80, 100.0, 12.0)).isTrue();
        assertThat(SoundService.shouldPlayAmbient(5L, null, 80, 200.0, 12.0)).isFalse();
        assertThat(SoundService.shouldPlayAmbient(50L, 10L, 80, 16.0, 12.0)).isFalse();
        assertThat(SoundService.shouldPlayAmbient(90L, 10L, 80, 16.0, 12.0)).isTrue();
    }

    @Test
    void ambientRangeOver64IsClampedAndWarned() {
        final Logger logger = mock(Logger.class);
        final SoundsSection oversized = new SoundsSection(
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                SoundEntry.inherit(),
                new AmbientSoundSection(true, AmbientSoundSection.DEFAULT_SOUND, 0.6f, 1.0f, 80.0, 80)
        );

        final SoundsSection validated = oversized.validatedGlobal(logger);
        assertThat(validated.ambient().range()).isEqualTo(AmbientSoundSection.MAX_RANGE);
        assertThat(oversized.ambient().resolve(AmbientSoundSection.defaults()).range())
                .isEqualTo(AmbientSoundSection.MAX_RANGE);
        verify(logger).warn(
                "Ambient sound range {} at {}.range exceeds maximum {}; clamping to {}",
                80.0,
                "sounds.ambient",
                AmbientSoundSection.MAX_RANGE,
                AmbientSoundSection.MAX_RANGE
        );
    }

    @Test
    void pruneAmbientCooldownsRemovesOfflineDeletedAndExpiredEntriesOnly() {
        final AetheryteRegistry registry = new AetheryteRegistry();
        final java.util.UUID worldId = java.util.UUID.randomUUID();
        final java.util.UUID ownerId = java.util.UUID.randomUUID();
        final org.bukkit.World world = mock(org.bukkit.World.class);
        org.mockito.Mockito.when(world.getUID()).thenReturn(worldId);
        org.mockito.Mockito.when(world.getPersistentDataContainer())
                .thenReturn(mock(org.bukkit.persistence.PersistentDataContainer.class));
        final Aetheryte activeAetheryte = new Aetheryte(
                java.util.UUID.randomUUID(), "Active", worldId, "world", 0, 64, 0, ownerId, 1L);
        registry.register(world, activeAetheryte);

        final SoundService service = new SoundService(
                null,
                SoundsSection::defaults,
                VariationRegistry.defaults(),
                registry,
                mock(Logger.class),
                false
        );

        final java.util.UUID onlinePlayer = java.util.UUID.randomUUID();
        final java.util.UUID offlinePlayer = java.util.UUID.randomUUID();
        final java.util.UUID deletedAetheryte = java.util.UUID.randomUUID();

        // Still within intervalTicks (80) at currentTick=200 -> retained
        service.recordAmbientCooldownForTest(onlinePlayer, activeAetheryte.id(), 160L);
        // Expired (200 - 100 >= 80) -> pruned
        final java.util.UUID expiredOnlinePlayer = java.util.UUID.randomUUID();
        service.recordAmbientCooldownForTest(expiredOnlinePlayer, activeAetheryte.id(), 100L);
        // Offline player -> pruned even if recent
        service.recordAmbientCooldownForTest(offlinePlayer, activeAetheryte.id(), 195L);
        // Deleted Aetheryte -> pruned even if recent
        service.recordAmbientCooldownForTest(onlinePlayer, deletedAetheryte, 195L);

        service.pruneAmbientCooldowns(200L, id -> id.equals(onlinePlayer) || id.equals(expiredOnlinePlayer));

        assertThat(service.ambientCooldownCacheSize()).isEqualTo(1);
        assertThat(service.hasAmbientCooldownEntry(onlinePlayer, activeAetheryte.id())).isTrue();
    }

    @Test
    void ambientCacheInvalidatesOnReloadAndGlobalConfigSwap() {
        final AtomicReference<SoundsSection> globalRef = new AtomicReference<>(SoundsSection.defaults());
        final SoundService service = new SoundService(
                null,
                globalRef::get,
                VariationRegistry.defaults(),
                new AetheryteRegistry(),
                mock(Logger.class),
                true
        );

        final ResolvedAmbient first = service.resolveAmbientSound(Aetheryte.DEFAULT_VARIATION);
        final ResolvedAmbient second = service.resolveAmbientSound(Aetheryte.DEFAULT_VARIATION);
        assertThat(first).isSameAs(second);
        assertThat(service.maxConfiguredAmbientRange()).isEqualTo(AmbientSoundSection.DEFAULT_RANGE);

        // Swapping the global config reference without calling reload() invalidates the cache
        final SoundsSection updatedGlobal = new SoundsSection(
                SoundEntry.inherit(), SoundEntry.inherit(), SoundEntry.inherit(),
                SoundEntry.inherit(), SoundEntry.inherit(), SoundEntry.inherit(),
                SoundEntry.inherit(), SoundEntry.inherit(),
                new AmbientSoundSection(true, "custom:new_hum", 0.9f, 1.5f, 36.0, 40)
        );
        globalRef.set(updatedGlobal);

        final ResolvedAmbient afterSwap = service.resolveAmbientSound(Aetheryte.DEFAULT_VARIATION);
        assertThat(afterSwap).isNotSameAs(first);
        assertThat(afterSwap.sound()).isEqualTo("custom:new_hum");
        assertThat(afterSwap.range()).isEqualTo(36.0);
        assertThat(service.maxConfiguredAmbientRange()).isEqualTo(36.0);

        // Explicit reload() clears cache and cooldowns
        final UUID playerId = UUID.randomUUID();
        final UUID aetheryteId = UUID.randomUUID();
        service.recordAmbientCooldownForTest(playerId, aetheryteId, 10L);
        service.reload();
        assertThat(service.ambientCooldownCacheSize()).isZero();
        final ResolvedAmbient afterReload = service.resolveAmbientSound(Aetheryte.DEFAULT_VARIATION);
        assertThat(afterReload).isNotSameAs(afterSwap).isEqualTo(afterSwap);
    }

    @Test
    void tickAmbientSkipsEmptyAndNullWorldsAndSchedulesOnlyPopulatedWorlds() {
        final AetheryteRegistry registry = new AetheryteRegistry();
        final UUID populatedWorldId = UUID.randomUUID();
        final UUID emptyWorldId = UUID.randomUUID();
        final World populatedWorld = mockWorld(populatedWorldId, "world");
        final World emptyWorld = mockWorld(emptyWorldId, "world_empty");

        registry.register(populatedWorld, new Aetheryte(
                UUID.randomUUID(), "Portal", populatedWorldId, "world", 0, 64, 0, UUID.randomUUID(), 1L));

        final Plugin plugin = mock(Plugin.class);
        final SoundService service = new SoundService(
                plugin,
                SoundsSection::defaults,
                VariationRegistry.defaults(),
                registry,
                mock(Logger.class),
                true
        );

        final EntityScheduler populatedScheduler = mock(EntityScheduler.class);
        final Player populatedPlayer = mock(Player.class);
        when(populatedPlayer.isOnline()).thenReturn(true);
        when(populatedPlayer.getWorld()).thenReturn(populatedWorld);
        when(populatedPlayer.getScheduler()).thenReturn(populatedScheduler);

        final EntityScheduler emptyScheduler = mock(EntityScheduler.class);
        final Player emptyPlayer = mock(Player.class);
        when(emptyPlayer.isOnline()).thenReturn(true);
        when(emptyPlayer.getWorld()).thenReturn(emptyWorld);
        when(emptyPlayer.getScheduler()).thenReturn(emptyScheduler);

        final EntityScheduler nullWorldScheduler = mock(EntityScheduler.class);
        final Player nullWorldPlayer = mock(Player.class);
        when(nullWorldPlayer.isOnline()).thenReturn(true);
        when(nullWorldPlayer.getWorld()).thenReturn(null);
        when(nullWorldPlayer.getScheduler()).thenReturn(nullWorldScheduler);

        final Player offlinePlayer = mock(Player.class);
        when(offlinePlayer.isOnline()).thenReturn(false);

        assertThat(service.shouldScheduleAmbientForPlayer(populatedPlayer)).isTrue();
        assertThat(service.shouldScheduleAmbientForPlayer(emptyPlayer)).isFalse();
        assertThat(service.shouldScheduleAmbientForPlayer(nullWorldPlayer)).isFalse();
        assertThat(service.shouldScheduleAmbientForPlayer(offlinePlayer)).isFalse();

        service.tickAmbient(
                0L,
                () -> List.of(populatedPlayer, emptyPlayer, nullWorldPlayer, offlinePlayer),
                id -> true
        );

        verify(populatedScheduler, times(1)).run(eq(plugin), any(), isNull());
        verify(emptyScheduler, never()).run(any(), any(), any());
        verify(nullWorldScheduler, never()).run(any(), any(), any());
    }

    @Test
    void playAmbientForPlayerHandlesAdaptiveWorldScanChunkScanCooldownsAndMalformedKeys() {
        final AetheryteRegistry registry = new AetheryteRegistry();
        final UUID worldId = UUID.randomUUID();
        final UUID emptyWorldId = UUID.randomUUID();
        final World world = mockWorld(worldId, "world");
        final World emptyWorld = mockWorld(emptyWorldId, "world_empty");
        final UUID ownerId = UUID.randomUUID();

        final AetheryteVariation base = AetheryteVariation.defaultVariation();
        final SoundsSection malformedSounds = new SoundsSection(
                SoundEntry.inherit(), SoundEntry.inherit(), SoundEntry.inherit(),
                SoundEntry.inherit(), SoundEntry.inherit(), SoundEntry.inherit(),
                SoundEntry.inherit(), SoundEntry.inherit(),
                new AmbientSoundSection(true, "INVALID KEY WITH SPACES!", 0.6f, 1.0f, 12.0, 80)
        );
        final AetheryteVariation malformedVariation = new AetheryteVariation(
                base.displayName(), base.item(), base.recipe(), base.model(), base.hitbox(),
                base.teleport(), base.placement(), base.limit(), base.warp(), base.bettermodel(),
                malformedSounds
        );
        final VariationRegistry variations = new VariationRegistry(
                Map.of(Aetheryte.DEFAULT_VARIATION, base, "broken", malformedVariation),
                mock(Logger.class)
        );

        final Aetheryte nearValid = new Aetheryte(
                UUID.randomUUID(), "Near", worldId, "world", 4, 64, 4, ownerId, 1L, Aetheryte.DEFAULT_VARIATION);
        final Aetheryte nearMalformed = new Aetheryte(
                UUID.randomUUID(), "Broken", worldId, "world", 5, 64, 5, ownerId, 2L, "broken");
        final Aetheryte farValid = new Aetheryte(
                UUID.randomUUID(), "Far", worldId, "world", 50, 64, 50, ownerId, 3L, Aetheryte.DEFAULT_VARIATION);
        registry.register(world, nearValid);
        registry.register(world, nearMalformed);
        registry.register(world, farValid);

        final SoundService service = new SoundService(
                null,
                SoundsSection::defaults,
                variations,
                registry,
                mock(Logger.class),
                true
        );

        final UUID playerId = UUID.randomUUID();
        final Player player = mock(Player.class);
        when(player.isOnline()).thenReturn(true);
        when(player.isValid()).thenReturn(true);
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.getLocation()).thenReturn(new Location(world, 4.5, 64.5, 4.5));

        // Adaptive world-list scan path (3 entries < 9 chunks for chunkRadius=1)
        service.playAmbientForPlayer(player, 1, 10L, 0L);
        verify(player, times(1)).playSound(any(Sound.class), eq(4.5), eq(64.5), eq(4.5));
        assertThat(service.hasAmbientCooldownEntry(playerId, nearValid.id())).isTrue();
        assertThat(service.hasAmbientCooldownEntry(playerId, nearMalformed.id())).isFalse();
        assertThat(service.hasAmbientCooldownEntry(playerId, farValid.id())).isFalse();

        // Still on cooldown at tick 50 (< 80 ticks)
        service.playAmbientForPlayer(player, 1, 50L, 0L);
        verify(player, times(1)).playSound(any(Sound.class), anyDouble(), anyDouble(), anyDouble());

        // Cooldown expired at tick 90 (90 - 10 >= 80)
        service.playAmbientForPlayer(player, 1, 90L, 0L);
        verify(player, times(2)).playSound(any(Sound.class), eq(4.5), eq(64.5), eq(4.5));

        // Player moved to empty world before task ran -> exits safely
        when(player.getLocation()).thenReturn(new Location(emptyWorld, 4.5, 64.5, 4.5));
        service.playAmbientForPlayer(player, 1, 200L, 0L);
        verify(player, times(2)).playSound(any(Sound.class), anyDouble(), anyDouble(), anyDouble());

        // Chunk-grid scan path (>= 9 entries for chunkRadius=1)
        for (int i = 0; i < 12; i++) {
            registry.register(world, new Aetheryte(
                    UUID.randomUUID(), "Extra" + i, worldId, "world",
                    100 + i * 32, 64, 100 + i * 32, ownerId, 10L + i));
        }
        when(player.getLocation()).thenReturn(new Location(world, 4.5, 64.5, 4.5));
        service.playAmbientForPlayer(player, 1, 200L, 0L);
        verify(player, times(3)).playSound(any(Sound.class), eq(4.5), eq(64.5), eq(4.5));
    }

    @Test
    @Tag("performance")
    void ambientScanScale200PlayersRange64AcrossEmptyAndPopulatedWorlds() {
        final AetheryteRegistry registry = new AetheryteRegistry();
        final UUID populatedWorldId = UUID.randomUUID();
        final UUID emptyWorldId = UUID.randomUUID();
        final World populatedWorld = mockWorld(populatedWorldId, "world");
        final World emptyWorld = mockWorld(emptyWorldId, "world_empty");

        // 20 portals in populatedWorld (sparse: 20 < 121 chunks at range 64)
        final UUID ownerId = UUID.randomUUID();
        for (int i = 0; i < 20; i++) {
            registry.register(populatedWorld, new Aetheryte(
                    UUID.randomUUID(), "P" + i, populatedWorldId, "world",
                    i * 32, 64, i * 32, ownerId, i + 1L));
        }

        final SoundsSection range64Global = new SoundsSection(
                SoundEntry.inherit(), SoundEntry.inherit(), SoundEntry.inherit(),
                SoundEntry.inherit(), SoundEntry.inherit(), SoundEntry.inherit(),
                SoundEntry.inherit(), SoundEntry.inherit(),
                new AmbientSoundSection(true, AmbientSoundSection.DEFAULT_SOUND, 0.6f, 1.2f, 64.0, 80)
        );
        final Plugin plugin = mock(Plugin.class);
        final SoundService service = new SoundService(
                plugin,
                () -> range64Global,
                VariationRegistry.defaults(),
                registry,
                mock(Logger.class),
                true
        );

        final AtomicInteger scheduledTasks = new AtomicInteger();
        final List<Player> players = new ArrayList<>(200);
        for (int i = 0; i < 200; i++) {
            final boolean inEmptyWorld = i < 100;
            final World w = inEmptyWorld ? emptyWorld : populatedWorld;
            final Location loc = new Location(w, (i % 20) * 32.0 + 4.0, 64.0, (i % 20) * 32.0 + 4.0);
            players.add(createLightweightPlayer(UUID.randomUUID(), w, loc, scheduledTasks));
        }

        // Warmup
        for (int iter = 0; iter < 5; iter++) {
            service.tickAmbient(0L, () -> players, id -> true);
        }
        scheduledTasks.set(0);

        final var threadMx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        final int iterations = 20;
        final long allocBefore = threadMx.getCurrentThreadAllocatedBytes();
        final long startNs = System.nanoTime();
        for (int iter = 0; iter < iterations; iter++) {
            service.tickAmbient(0L, () -> players, id -> true);
        }
        final long elapsedNs = System.nanoTime() - startNs;
        final long allocBytes = threadMx.getCurrentThreadAllocatedBytes() - allocBefore;
        final double avgMs = (elapsedNs / 1_000_000.0) / iterations;
        final double avgAllocKb = (allocBytes / 1024.0) / iterations;

        System.out.printf(Locale.US,
                "[Ambient Scale 200 players range=64 x%d ticks] scheduled=%d/tick, avg=%.3f ms/tick, total=%.2f ms, alloc=%.1f KB/tick%n",
                iterations, scheduledTasks.get() / iterations, avgMs, elapsedNs / 1_000_000.0, avgAllocKb);

        // Only the 100 populated-world players are scheduled per tick (100 empty-world players skipped)
        assertThat(scheduledTasks.get()).isEqualTo(100 * iterations);
        assertThat(avgMs).isLessThan(10.0);
    }

    private static World mockWorld(final UUID worldId, final String name) {
        final World world = mock(World.class);
        when(world.getUID()).thenReturn(worldId);
        when(world.getName()).thenReturn(name);
        when(world.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
        return world;
    }

    @SuppressWarnings("unchecked")
    private static Player createLightweightPlayer(
            final UUID playerId,
            final World world,
            final Location location,
            final AtomicInteger scheduledCounter
    ) {
        final EntityScheduler scheduler = (EntityScheduler) Proxy.newProxyInstance(
                EntityScheduler.class.getClassLoader(),
                new Class<?>[]{EntityScheduler.class},
                (proxy, method, args) -> {
                    if ("run".equals(method.getName()) && args != null && args.length >= 2 && args[1] instanceof Consumer<?> task) {
                        scheduledCounter.incrementAndGet();
                        ((Consumer<ScheduledTask>) task).accept(null);
                        return null;
                    }
                    return null;
                }
        );
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isOnline", "isValid" -> true;
                    case "getUniqueId" -> playerId;
                    case "getWorld" -> world;
                    case "getLocation" -> location;
                    case "getScheduler" -> scheduler;
                    case "playSound" -> null;
                    default -> null;
                }
        );
    }
}
