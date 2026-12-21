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
package net.sabafly.clickportals.visual;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.event.EventManager;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import com.github.retrooper.packetevents.util.LogManager;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity.InteractAction;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import net.sabafly.clickportals.aetheryte.Aetheryte;
import net.sabafly.clickportals.message.Messages;
import net.sabafly.clickportals.variation.VariationRegistry;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

class PacketEventsHologramServiceTest {

    private record SentPacket(Player player, PacketWrapper<?> wrapper) {}

    private @Nullable PacketEventsAPI<?> previousApi;
    private EventManager mockEventManager;

    @BeforeEach
    void setUpPacketEventsMock() {
        previousApi = PacketEvents.getAPI();
        final PacketEventsAPI<?> mockApi = mock(PacketEventsAPI.class);
        final ServerManager mockServerManager = mock(ServerManager.class);
        mockEventManager = mock(EventManager.class);
        when(mockServerManager.getVersion()).thenReturn(ServerVersion.getLatest());
        when(mockApi.getSettings()).thenReturn(new PacketEventsSettings());
        when(mockApi.getServerManager()).thenReturn(mockServerManager);
        when(mockApi.getEventManager()).thenReturn(mockEventManager);
        when(mockApi.getNettyManager()).thenReturn(TestPacketBuffers.createNettyManager());
        when(mockApi.getLogManager()).thenReturn(mock(LogManager.class));
        PacketEvents.setAPI(mockApi);
    }

    @AfterEach
    void tearDownPacketEventsMock() {
        PacketEvents.setAPI(previousApi);
    }

    private static World mockWorld(final UUID worldId, final String name) {
        final World world = mock(World.class);
        when(world.getUID()).thenReturn(worldId);
        when(world.getName()).thenReturn(name);
        return world;
    }

    private static Player mockPlayer(final UUID playerId, final World world) {
        final Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.getWorld()).thenReturn(world);
        when(player.isOnline()).thenReturn(true);
        when(player.locale()).thenReturn(Locale.ENGLISH);
        return player;
    }

    private static Aetheryte createAetheryte(final UUID id, final String name, final World world, final int x) {
        return new Aetheryte(
                id,
                name,
                world.getUID(),
                world.getName(),
                x,
                64,
                20,
                UUID.randomUUID(),
                1000L,
                "default"
        );
    }

    private static List<WrapperPlayServerSpawnEntity> spawnsFor(
            final List<SentPacket> packets,
            final Player player
    ) {
        final List<WrapperPlayServerSpawnEntity> result = new ArrayList<>();
        for (final SentPacket packet : packets) {
            if (packet.player().equals(player) && packet.wrapper() instanceof WrapperPlayServerSpawnEntity spawn) {
                result.add(spawn);
            }
        }
        return result;
    }

    private static List<WrapperPlayServerDestroyEntities> destroysFor(
            final List<SentPacket> packets,
            final Player player
    ) {
        final List<WrapperPlayServerDestroyEntities> result = new ArrayList<>();
        for (final SentPacket packet : packets) {
            if (packet.player().equals(player) && packet.wrapper() instanceof WrapperPlayServerDestroyEntities destroy) {
                result.add(destroy);
            }
        }
        return result;
    }

    private static List<Integer> destroyedIdsFor(final List<SentPacket> packets, final Player player) {
        final List<Integer> ids = new ArrayList<>();
        for (final WrapperPlayServerDestroyEntities destroy : destroysFor(packets, player)) {
            for (final int id : destroy.getEntityIds()) {
                ids.add(id);
            }
        }
        return ids;
    }

    private static final class TestHarness {
        record DelayedTask(Player player, Runnable task, long delayTicks) {}

        final List<SentPacket> sentPackets = Collections.synchronizedList(new ArrayList<>());
        final List<Player> onlinePlayers = Collections.synchronizedList(new ArrayList<>());
        final AtomicLong clock = new AtomicLong(1_000L);
        final Queue<Runnable> queuedTasks = new ArrayDeque<>();
        final Queue<DelayedTask> delayedTasks = new ArrayDeque<>();
        final PacketEventsHologramService service;

        TestHarness(
                final PacketEventsHologramService.EntityIdAllocator allocator,
                final Predicate<UUID> externalModelPredicate,
                final boolean deferPlayerTasks
        ) {
            this.service = new PacketEventsHologramService(
                    48.0,
                    VariationRegistry.defaults(),
                    Messages.defaults(),
                    externalModelPredicate,
                    LoggerFactory.getLogger(PacketEventsHologramServiceTest.class),
                    allocator,
                    (player, wrapper) -> {
                        sentPackets.add(new SentPacket(player, wrapper));
                        return true;
                    },
                    () -> List.copyOf(onlinePlayers),
                    deferPlayerTasks
                            ? (player, task) -> queuedTasks.add(task)
                            : (player, task) -> task.run(),
                    (player, task, delayTicks) -> delayedTasks.add(new DelayedTask(player, task, delayTicks)),
                    clock::get,
                    () -> true,
                    false
            );
        }

        void runQueuedTasks() {
            while (!queuedTasks.isEmpty()) {
                final Runnable next = queuedTasks.poll();
                if (next != null) {
                    next.run();
                }
            }
        }

        void runDelayedTasks() {
            while (!delayedTasks.isEmpty()) {
                final DelayedTask next = delayedTasks.poll();
                if (next != null) {
                    next.task().run();
                }
            }
        }
    }

    @Test
    void serviceConstructsWithExternalModelPredicateAndHandlesLifecycleSafely() {
        PacketEvents.setAPI(null);
        final UUID targetId = UUID.randomUUID();

        final PacketEventsHologramService service = new PacketEventsHologramService(
                48.0,
                VariationRegistry.defaults(),
                Messages.defaults(),
                targetId::equals
        );

        final Aetheryte aetheryte = new Aetheryte(
                targetId,
                "Test Aetheryte",
                UUID.randomUUID(),
                "world",
                10,
                64,
                20,
                UUID.randomUUID(),
                System.currentTimeMillis(),
                "default"
        );

        // Safe in test environment without PacketEvents runtime
        service.showAetheryte(aetheryte);
        service.hideAetheryte(targetId);
        service.refreshPlayer(mock(Player.class), List.of(aetheryte));
        service.removePlayer(UUID.randomUUID());
        service.destroyAll();

        assertThat(service.resolveInteractionTarget(9999)).isEmpty();
    }

    @Test
    void shouldSendBodyDisplaySuppressesBlockDisplayWhenExternalModelPredicateReturnsTrue() {
        final UUID targetId = UUID.randomUUID();
        final UUID otherId = UUID.randomUUID();

        final PacketEventsHologramService service = new PacketEventsHologramService(
                48.0,
                VariationRegistry.defaults(),
                Messages.defaults(),
                targetId::equals
        );

        // When external model predicate returns true (e.g. BetterModel active), body display is suppressed
        assertThat(service.shouldSendBodyDisplay(targetId)).isFalse();
        // When external model predicate returns false, body display is sent
        assertThat(service.shouldSendBodyDisplay(otherId)).isTrue();
    }

    @Test
    void sendPlacementCooldownIsSafeInTestEnvironment() {
        PacketEvents.setAPI(null);
        final Player player = mock(Player.class);
        // Does not throw even when PacketEvents API is not initialized
        PacketEventsHologramService.sendPlacementCooldown(player, 60);
        PacketEventsHologramService.sendPlacementCooldown(player, -1);
    }

    @Test
    void usesInjectedWorldScopedAllocatorAndFallbackProducesPositiveUniqueIds() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(100);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, false);
        harness.onlinePlayers.add(player);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Alpha", world, 10);
        harness.service.showAetheryte(aetheryte);

        final List<WrapperPlayServerSpawnEntity> spawns = spawnsFor(harness.sentPackets, player);
        assertThat(spawns).hasSize(3);
        assertThat(spawns).extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(100, 101, 102);

        // Default allocator falls back cleanly without a Bukkit server and yields positive unique IDs
        final PacketEventsHologramService.EntityIdAllocator defaultAllocator =
                PacketEventsHologramService.createDefaultEntityIdAllocator();
        final Set<Integer> fallbackIds = new HashSet<>();
        for (int i = 0; i < 10; i++) {
            final int next = defaultAllocator.nextEntityId(world);
            assertThat(next).isPositive();
            fallbackIds.add(next);
        }
        assertThat(fallbackIds).hasSize(10);

        // Fallback counter wraps cleanly back to a positive ID at Integer.MAX_VALUE
        final AtomicInteger wrapCounter = new AtomicInteger(Integer.MAX_VALUE);
        assertThat(PacketEventsHologramService.nextFallbackEntityId(wrapCounter)).isEqualTo(Integer.MAX_VALUE);
        assertThat(PacketEventsHologramService.nextFallbackEntityId(wrapCounter)).isPositive();
    }

    @Test
    void overlappingEntityIdsAcrossWorldsAreIsolatedForInteractHideRefreshAndDestroyAll() {
        final World worldA = mockWorld(UUID.randomUUID(), "world");
        final World worldB = mockWorld(UUID.randomUUID(), "world_nether");
        final Player playerA = mockPlayer(UUID.randomUUID(), worldA);
        final Player playerB = mockPlayer(UUID.randomUUID(), worldB);

        final Map<UUID, AtomicInteger> perWorldCounters = new HashMap<>();
        perWorldCounters.put(worldA.getUID(), new AtomicInteger(1));
        perWorldCounters.put(worldB.getUID(), new AtomicInteger(1));

        final TestHarness harness = new TestHarness(
                w -> perWorldCounters.computeIfAbsent(w.getUID(), ignored -> new AtomicInteger(1)).getAndIncrement(),
                id -> false,
                false
        );
        harness.onlinePlayers.add(playerA);
        harness.onlinePlayers.add(playerB);

        final Aetheryte aetheryteA = createAetheryte(UUID.randomUUID(), "OverworldHub", worldA, 10);
        final Aetheryte aetheryteB = createAetheryte(UUID.randomUUID(), "NetherHub", worldB, 20);

        final List<String> clicked = new ArrayList<>();
        harness.service.setInteractionHandler((p, id) -> clicked.add(p.getUniqueId() + ":" + id));

        harness.service.showAetheryte(aetheryteA);
        harness.service.showAetheryte(aetheryteB);

        // Both worlds got identical entity IDs (1, 2, 3) and both resolve cleanly per world
        assertThat(harness.service.resolveInteractionTarget(worldA.getUID(), 3)).contains(aetheryteA.id());
        assertThat(harness.service.resolveInteractionTarget(worldB.getUID(), 3)).contains(aetheryteB.id());

        assertThat(harness.service.handleIncomingInteract(
                playerA.getUniqueId(), playerA, 3, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND)).isTrue();
        assertThat(harness.service.handleIncomingInteract(
                playerB.getUniqueId(), playerB, 3, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND)).isTrue();
        assertThat(clicked).containsExactly(
                playerA.getUniqueId() + ":" + aetheryteA.id(),
                playerB.getUniqueId() + ":" + aetheryteB.id()
        );

        // Hiding worldA Aetheryte must ONLY destroy for playerA and never send DESTROY_ENTITIES to playerB
        harness.sentPackets.clear();
        harness.service.hideAetheryte(aetheryteA.id());
        assertThat(destroyedIdsFor(harness.sentPackets, playerA)).containsExactlyInAnyOrder(1, 2, 3);
        assertThat(destroyedIdsFor(harness.sentPackets, playerB)).isEmpty();
        assertThat(harness.service.resolveInteractionTarget(worldB.getUID(), 3)).contains(aetheryteB.id());

        // Moving playerA from worldA to worldB must NOT send old-world DESTROY_ENTITIES
        harness.service.showAetheryte(aetheryteA);
        harness.sentPackets.clear();
        when(playerA.getWorld()).thenReturn(worldB);
        harness.service.refreshPlayer(playerA, List.of(aetheryteB));
        assertThat(destroysFor(harness.sentPackets, playerA)).isEmpty();
        assertThat(spawnsFor(harness.sentPackets, playerA))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(1, 2, 3);

        // Same-world refresh destroys ONLY that player's spawned IDs in that world
        final World worldC = mockWorld(UUID.randomUUID(), "world_the_end");
        perWorldCounters.put(worldC.getUID(), new AtomicInteger(700));
        final Aetheryte aetheryteC = createAetheryte(UUID.randomUUID(), "EndHub", worldC, 30);
        final Player playerC = mockPlayer(UUID.randomUUID(), worldC);
        harness.onlinePlayers.add(playerC);
        harness.service.showAetheryte(aetheryteC);

        harness.sentPackets.clear();
        harness.service.refreshPlayer(playerA, List.of(aetheryteB));
        assertThat(destroyedIdsFor(harness.sentPackets, playerA)).containsExactlyInAnyOrder(1, 2, 3);
        assertThat(destroyedIdsFor(harness.sentPackets, playerA)).doesNotContain(700, 701, 702);

        // destroyAll destroys each player's own active world entities only
        harness.sentPackets.clear();
        harness.service.destroyAll();
        assertThat(destroyedIdsFor(harness.sentPackets, playerA)).containsExactlyInAnyOrder(1, 2, 3);
        assertThat(destroyedIdsFor(harness.sentPackets, playerB)).containsExactlyInAnyOrder(1, 2, 3);
        assertThat(destroyedIdsFor(harness.sentPackets, playerC)).containsExactlyInAnyOrder(700, 701, 702);
    }

    @Test
    void unloadWorldClearsCachedIdsSoReloadAllocatesFreshIds() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(50);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, false);
        harness.onlinePlayers.add(player);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Hub", world, 10);
        harness.service.showAetheryteToPlayer(player, aetheryte);
        assertThat(spawnsFor(harness.sentPackets, player))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(50, 51, 52);

        harness.service.unloadWorld(world.getUID());
        assertThat(harness.service.resolveInteractionTarget(world.getUID(), 52)).isEmpty();

        harness.sentPackets.clear();
        harness.service.showAetheryteToPlayer(player, aetheryte);
        assertThat(spawnsFor(harness.sentPackets, player))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(53, 54, 55);
    }

    @Test
    void externalSpawnCollisionDetachesImmediatelyDestroysOnlySiblingsAndRespawnsWithFreshIdsAndUuids() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(10);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, true);
        harness.onlinePlayers.add(player);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Hub", world, 10);
        harness.service.showAetheryte(aetheryte);

        final List<WrapperPlayServerSpawnEntity> initialSpawns = spawnsFor(harness.sentPackets, player);
        assertThat(initialSpawns).hasSize(3);
        final int oldBodyId = initialSpawns.get(0).getEntityId();
        final int oldTextId = initialSpawns.get(1).getEntityId();
        final int oldInteractionId = initialSpawns.get(2).getEntityId();
        final Set<UUID> initialUuids = Set.of(
                initialSpawns.get(0).getUUID().orElseThrow(),
                initialSpawns.get(1).getUUID().orElseThrow(),
                initialSpawns.get(2).getUUID().orElseThrow()
        );

        // Own SPAWN_ENTITY packet with matching child UUID must NOT trigger recovery
        harness.service.handleOutgoingSpawnEntity(
                player.getUniqueId(), player, oldInteractionId, initialSpawns.get(2).getUUID(), false);
        assertThat(harness.queuedTasks).isEmpty();

        // External plugin spawns an entity on oldInteractionId with a different UUID
        harness.sentPackets.clear();
        harness.service.handleOutgoingSpawnEntity(
                player.getUniqueId(), player, oldInteractionId, Optional.of(UUID.randomUUID()), false);

        // Even BEFORE recovery executes, ClickPortals no longer intercepts clicks on the colliding ID
        final List<UUID> clickedTargets = new ArrayList<>();
        harness.service.setInteractionHandler((p, id) -> clickedTargets.add(id));
        assertThat(harness.service.handleIncomingInteract(
                player.getUniqueId(), player, oldInteractionId, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND))
                .isFalse();
        assertThat(harness.queuedTasks).hasSize(1);

        // Coalescing: a second collision on the same set before recovery runs queues no duplicate task
        harness.service.handleOutgoingSpawnEntity(
                player.getUniqueId(), player, oldTextId, Optional.of(UUID.randomUUID()), false);
        assertThat(harness.queuedTasks).hasSize(1);

        // Run recovery: must destroy ONLY surviving non-colliding sibling (oldBodyId) and respawn fresh set
        harness.runQueuedTasks();
        assertThat(destroyedIdsFor(harness.sentPackets, player)).containsExactly(oldBodyId);
        assertThat(destroyedIdsFor(harness.sentPackets, player)).doesNotContain(oldInteractionId, oldTextId);

        final List<WrapperPlayServerSpawnEntity> respawned = spawnsFor(harness.sentPackets, player);
        assertThat(respawned).hasSize(3);
        assertThat(respawned).extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(13, 14, 15);
        for (final WrapperPlayServerSpawnEntity spawn : respawned) {
            assertThat(initialUuids).doesNotContain(spawn.getUUID().orElseThrow());
        }

        // Clicking new interaction ID triggers ClickPortals; clicking old colliding ID does not
        harness.clock.addAndGet(200L);
        assertThat(harness.service.handleIncomingInteract(
                player.getUniqueId(), player, 15, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND)).isTrue();
        assertThat(clickedTargets).containsExactly(aetheryte.id());
        assertThat(harness.service.handleIncomingInteract(
                player.getUniqueId(), player, oldInteractionId, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND))
                .isFalse();
    }

    @Test
    void multiPlayerSharedRecoveryAndSinglePlayerCollisionIsolation() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player1 = mockPlayer(UUID.randomUUID(), world);
        final Player player2 = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(100);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, true);
        harness.onlinePlayers.add(player1);
        harness.onlinePlayers.add(player2);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Hub", world, 10);
        harness.service.showAetheryte(aetheryte);

        final List<UUID> clicks = new ArrayList<>();
        harness.service.setInteractionHandler((p, id) -> clicks.add(p.getUniqueId()));

        // External collision only on player1; player2 was NOT sent the colliding packet
        harness.sentPackets.clear();
        harness.service.handleOutgoingSpawnEntity(
                player1.getUniqueId(), player1, 102, Optional.of(UUID.randomUUID()), false);
        harness.runQueuedTasks();

        // Player1 moved to 103..105; Player2 stays untouched on 100..102 and can still click 102
        assertThat(spawnsFor(harness.sentPackets, player1))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(103, 104, 105);
        assertThat(spawnsFor(harness.sentPackets, player2)).isEmpty();
        assertThat(harness.service.handleIncomingInteract(
                player2.getUniqueId(), player2, 102, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND)).isTrue();
        assertThat(clicks).containsExactly(player2.getUniqueId());

        // Now player2 also collides on 102 -> player2 adopts the ALREADY allocated 103..105 without wasting IDs
        harness.sentPackets.clear();
        harness.service.handleOutgoingSpawnEntity(
                player2.getUniqueId(), player2, 102, Optional.of(UUID.randomUUID()), false);
        harness.runQueuedTasks();
        assertThat(spawnsFor(harness.sentPackets, player2))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(103, 104, 105);
        assertThat(counter.get()).isEqualTo(106);

        // Two players colliding simultaneously share one newly allocated ClientEntitySet
        harness.sentPackets.clear();
        harness.service.handleOutgoingSpawnEntity(
                player1.getUniqueId(), player1, 105, Optional.of(UUID.randomUUID()), false);
        harness.service.handleOutgoingSpawnEntity(
                player2.getUniqueId(), player2, 105, Optional.of(UUID.randomUUID()), false);
        harness.runQueuedTasks();
        assertThat(spawnsFor(harness.sentPackets, player1))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(106, 107, 108);
        assertThat(spawnsFor(harness.sentPackets, player2))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(106, 107, 108);
        assertThat(counter.get()).isEqualTo(109);
    }

    @Test
    void externalDestroyCollisionRecoversWhileSelfAndCancelledDestroysAreIgnored() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(200);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, false);
        harness.onlinePlayers.add(player);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Hub", world, 10);
        harness.service.showAetheryte(aetheryte);

        // Simulate PacketEvents onPacketSend observing ClickPortals' own DESTROY_ENTITIES from refreshPlayer
        harness.sentPackets.clear();
        harness.service.refreshPlayer(player, List.of(aetheryte));
        final List<WrapperPlayServerDestroyEntities> refreshDestroys = destroysFor(harness.sentPackets, player);
        assertThat(refreshDestroys).hasSize(1);
        harness.sentPackets.clear();
        // Even though refreshPlayer immediately respawned IDs 200, 201, 202, feeding back own destroy does not recover
        harness.service.handleOutgoingDestroyEntities(
                player.getUniqueId(), player, refreshDestroys.getFirst().getEntityIds(), false);
        assertThat(harness.sentPackets).isEmpty();

        // Cancelled external DESTROY_ENTITIES must NOT trigger recovery
        harness.service.handleOutgoingDestroyEntities(player.getUniqueId(), player, new int[]{202}, true);
        assertThat(harness.sentPackets).isEmpty();

        // Cancelled external SPAWN_ENTITY must NOT trigger recovery
        harness.service.handleOutgoingSpawnEntity(
                player.getUniqueId(), player, 202, Optional.of(UUID.randomUUID()), true);
        assertThat(harness.sentPackets).isEmpty();

        // Real uncancelled external DESTROY_ENTITIES containing 202 destroys 200, 201 and respawns 203..205
        harness.service.handleOutgoingDestroyEntities(player.getUniqueId(), player, new int[]{202, 99999}, false);
        assertThat(destroyedIdsFor(harness.sentPackets, player)).containsExactlyInAnyOrder(200, 201);
        assertThat(spawnsFor(harness.sentPackets, player))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(203, 204, 205);

        // hideAetheryte / hideAetheryteFromPlayer own DESTROY_ENTITIES do not trigger recovery
        harness.sentPackets.clear();
        harness.service.hideAetheryteFromPlayer(player, aetheryte);
        final List<WrapperPlayServerDestroyEntities> hideDestroys = destroysFor(harness.sentPackets, player);
        assertThat(hideDestroys).hasSize(1);
        harness.sentPackets.clear();
        harness.service.handleOutgoingDestroyEntities(
                player.getUniqueId(), player, hideDestroys.getFirst().getEntityIds(), false);
        assertThat(harness.sentPackets).isEmpty();
    }

    @Test
    void recoveryRateLimitingPreventsRunawayRespawnLoopAndRecoversAfterWindow() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(300);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, false);
        harness.onlinePlayers.add(player);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Hub", world, 10);
        harness.service.showAetheryte(aetheryte);

        // Trigger MAX_RECOVERIES_PER_WINDOW collisions within the window
        for (int i = 0; i < PacketEventsHologramService.MAX_RECOVERIES_PER_WINDOW; i++) {
            final int currentInteractionId = 302 + (i * 3);
            harness.service.handleOutgoingSpawnEntity(
                    player.getUniqueId(), player, currentInteractionId, Optional.of(UUID.randomUUID()), false);
        }
        final int expectedAfterCap = 300 + (PacketEventsHologramService.MAX_RECOVERIES_PER_WINDOW + 1) * 3;
        assertThat(counter.get()).isEqualTo(expectedAfterCap);

        // Next collision inside the same window is rate-limited (no further ID allocations or respawns)
        harness.sentPackets.clear();
        final int cappedInteractionId = expectedAfterCap - 1;
        harness.service.handleOutgoingSpawnEntity(
                player.getUniqueId(), player, cappedInteractionId, Optional.of(UUID.randomUUID()), false);
        assertThat(counter.get()).isEqualTo(expectedAfterCap);
        assertThat(spawnsFor(harness.sentPackets, player)).isEmpty();
        assertThat(harness.delayedTasks).hasSize(1);

        // Advance clock past RECOVERY_WINDOW_MS and execute scheduled delayed retry
        harness.clock.addAndGet(PacketEventsHologramService.RECOVERY_WINDOW_MS + 1L);
        harness.runDelayedTasks();
        assertThat(counter.get()).isEqualTo(expectedAfterCap + 3);
        assertThat(spawnsFor(harness.sentPackets, player)).hasSize(3);
    }

    @Test
    void suppressedBodyDisplayIsNotSpawnedTrackedOrDestroyedWhenExternalModelActive() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(400);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> true, false);
        harness.onlinePlayers.add(player);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "ModelHub", world, 10);
        harness.service.showAetheryte(aetheryte);

        // bodyDisplayId=400 was NOT spawned; only 401 (text) and 402 (interaction) were spawned
        assertThat(spawnsFor(harness.sentPackets, player))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(401, 402);

        // Unspawned bodyDisplayId=400 must not be intercepted or trigger collision recovery
        assertThat(harness.service.handleIncomingInteract(
                player.getUniqueId(), player, 400, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND)).isFalse();
        harness.sentPackets.clear();
        harness.service.handleOutgoingSpawnEntity(
                player.getUniqueId(), player, 400, Optional.of(UUID.randomUUID()), false);
        assertThat(harness.sentPackets).isEmpty();

        // hideAetheryte destroys ONLY spawned IDs 401 and 402 (excludes 400)
        harness.service.hideAetheryte(aetheryte.id());
        assertThat(destroyedIdsFor(harness.sentPackets, player)).containsExactlyInAnyOrder(401, 402);
    }

    @Test
    void removePlayerAndUserDisconnectClearVisualState() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(500);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, false);
        harness.onlinePlayers.add(player);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Hub", world, 10);
        harness.service.showAetheryte(aetheryte);

        harness.service.removePlayer(player.getUniqueId());
        assertThat(harness.service.handleIncomingInteract(
                player.getUniqueId(), player, 502, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND)).isFalse();

        harness.service.showAetheryte(aetheryte);
        assertThat(harness.service.handleIncomingInteract(
                player.getUniqueId(), player, 502, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND)).isTrue();

        harness.service.handleUserDisconnect(player.getUniqueId());
        assertThat(harness.service.handleIncomingInteract(
                player.getUniqueId(), player, 502, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND)).isFalse();
    }

    @Test
    void registersAndUnregistersInteractAndCollisionMonitorListeners() {
        final PacketEventsHologramService service = new PacketEventsHologramService(
                48.0,
                VariationRegistry.defaults(),
                Messages.defaults(),
                id -> false
        );

        final ArgumentCaptor<PacketListenerCommon> registeredCaptor =
                ArgumentCaptor.forClass(PacketListenerCommon.class);
        org.mockito.Mockito.verify(mockEventManager, org.mockito.Mockito.times(2))
                .registerListener(registeredCaptor.capture());
        assertThat(registeredCaptor.getAllValues())
                .extracting(PacketListenerCommon::getPriority)
                .containsExactlyInAnyOrder(PacketListenerPriority.NORMAL, PacketListenerPriority.MONITOR);

        service.destroyAll();
        for (final PacketListenerCommon listener : registeredCaptor.getAllValues()) {
            org.mockito.Mockito.verify(mockEventManager).unregisterListener(listener);
        }
    }

    @Test
    void sameWorldRedisplaySkipsCollidedEntityIdsWithoutAffectingSiblingsOrOtherPlayers() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player1 = mockPlayer(UUID.randomUUID(), world);
        final Player player2 = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(100);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, true);
        harness.onlinePlayers.add(player1);
        harness.onlinePlayers.add(player2);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Hub", world, 10);
        harness.service.showAetheryte(aetheryte);

        final List<UUID> clickedBy = new ArrayList<>();
        harness.service.setInteractionHandler((p, id) -> clickedBy.add(p.getUniqueId()));

        // External collision on interactionId=102 for player1; recovery task is still deferred
        harness.service.handleOutgoingSpawnEntity(
                player1.getUniqueId(), player1, 102, Optional.of(UUID.randomUUID()), false);

        // Same-world refreshPlayer must NOT re-send or re-own collided ID 102, while keeping 100 and 101
        harness.sentPackets.clear();
        harness.service.refreshPlayer(player1, List.of(aetheryte));
        assertThat(destroyedIdsFor(harness.sentPackets, player1)).containsExactlyInAnyOrder(100, 101);
        assertThat(spawnsFor(harness.sentPackets, player1))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(100, 101);
        assertThat(harness.service.handleIncomingInteract(
                player1.getUniqueId(), player1, 102, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND))
                .isFalse();

        // showAetheryteToPlayer and showAetheryte must also skip 102 for player1, while player2 keeps 100..102
        harness.sentPackets.clear();
        harness.service.showAetheryteToPlayer(player1, aetheryte);
        assertThat(spawnsFor(harness.sentPackets, player1))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(100, 101);

        harness.sentPackets.clear();
        harness.service.showAetheryte(aetheryte);
        assertThat(spawnsFor(harness.sentPackets, player1))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(100, 101);
        assertThat(spawnsFor(harness.sentPackets, player2))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(100, 101, 102);
        assertThat(harness.service.handleIncomingInteract(
                player2.getUniqueId(), player2, 102, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND))
                .isTrue();
        assertThat(clickedBy).containsExactly(player2.getUniqueId());

        // Drain deferred recovery -> allocates 103..105 for player1
        harness.runQueuedTasks();
        assertThat(counter.get()).isEqualTo(106);

        // Now verify rate-limited collision + chunk unload/reload also never re-sends the collided ID
        final TestHarness immediateHarness = new TestHarness(
                w -> counter.getAndIncrement(), id -> false, false);
        immediateHarness.onlinePlayers.add(player1);
        final Aetheryte aetheryte2 = createAetheryte(UUID.randomUUID(), "Hub2", world, 30);
        immediateHarness.service.showAetheryte(aetheryte2); // 106, 107, 108

        for (int i = 0; i < PacketEventsHologramService.MAX_RECOVERIES_PER_WINDOW; i++) {
            final int interactionId = 108 + (i * 3);
            immediateHarness.service.handleOutgoingSpawnEntity(
                    player1.getUniqueId(), player1, interactionId, Optional.of(UUID.randomUUID()), false);
        }
        // 6th collision (123) is rate-limited; delayed retry is queued
        final int rateLimitedInteractionId = 108 + (PacketEventsHologramService.MAX_RECOVERIES_PER_WINDOW * 3);
        immediateHarness.service.handleOutgoingSpawnEntity(
                player1.getUniqueId(), player1, rateLimitedInteractionId, Optional.of(UUID.randomUUID()), false);
        assertThat(immediateHarness.delayedTasks).hasSize(1);

        // Same-world re-display while rate-limited must skip 123 and not queue duplicate retries
        immediateHarness.sentPackets.clear();
        immediateHarness.service.refreshPlayer(player1, List.of(aetheryte2));
        assertThat(spawnsFor(immediateHarness.sentPackets, player1))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(rateLimitedInteractionId - 2, rateLimitedInteractionId - 1);
        assertThat(immediateHarness.delayedTasks).hasSize(1);

        // Chunk unload -> advance past rate limit -> chunk reload recovers cleanly without touching 123
        immediateHarness.service.hideAetheryteFromPlayer(player1, aetheryte2);
        immediateHarness.clock.addAndGet(PacketEventsHologramService.RECOVERY_WINDOW_MS + 1L);
        immediateHarness.sentPackets.clear();
        immediateHarness.service.showAetheryteToPlayer(player1, aetheryte2);
        final List<Integer> spawnedIdsAfterChunkReload = spawnsFor(immediateHarness.sentPackets, player1).stream()
                .map(WrapperPlayServerSpawnEntity::getEntityId)
                .toList();
        assertThat(spawnedIdsAfterChunkReload).doesNotContain(rateLimitedInteractionId);
        assertThat(spawnedIdsAfterChunkReload).contains(
                rateLimitedInteractionId + 1,
                rateLimitedInteractionId + 2,
                rateLimitedInteractionId + 3
        );
    }

    @Test
    void rateLimitedCollisionSchedulesCoalescedDelayedRetryAndValidatesState() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final World otherWorld = mockWorld(UUID.randomUUID(), "world_nether");
        final Player player = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(300);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, false);
        harness.onlinePlayers.add(player);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Hub", world, 10);
        harness.service.showAetheryte(aetheryte);

        for (int i = 0; i < PacketEventsHologramService.MAX_RECOVERIES_PER_WINDOW; i++) {
            harness.service.handleOutgoingSpawnEntity(
                    player.getUniqueId(), player, 302 + (i * 3), Optional.of(UUID.randomUUID()), false);
        }
        final int cappedBase = 300 + (PacketEventsHologramService.MAX_RECOVERIES_PER_WINDOW * 3); // 315, 316, 317

        // 6th and 7th collisions in the same window coalesce into a single delayed retry
        harness.service.handleOutgoingSpawnEntity(
                player.getUniqueId(), player, cappedBase + 2, Optional.of(UUID.randomUUID()), false);
        harness.service.handleOutgoingSpawnEntity(
                player.getUniqueId(), player, cappedBase + 1, Optional.of(UUID.randomUUID()), false);
        assertThat(harness.delayedTasks).hasSize(1);
        final TestHarness.DelayedTask retry = harness.delayedTasks.peek();
        assertThat(retry).isNotNull();
        assertThat(retry.delayTicks()).isGreaterThanOrEqualTo(PacketEventsHologramService.RECOVERY_WINDOW_MS / 50L);

        // Advance past window and run retry -> destroys remaining sibling (315) and respawns 318..320
        harness.sentPackets.clear();
        harness.clock.addAndGet(PacketEventsHologramService.RECOVERY_WINDOW_MS + 1L);
        harness.runDelayedTasks();
        assertThat(destroyedIdsFor(harness.sentPackets, player)).containsExactly(cappedBase);
        assertThat(spawnsFor(harness.sentPackets, player))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(cappedBase + 3, cappedBase + 4, cappedBase + 5);

        final List<UUID> clicked = new ArrayList<>();
        harness.service.setInteractionHandler((p, id) -> clicked.add(id));
        assertThat(harness.service.handleIncomingInteract(
                player.getUniqueId(), player, cappedBase + 5, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND))
                .isTrue();
        assertThat(clicked).containsExactly(aetheryte.id());

        // Verify delayed retry aborts safely if player went offline, changed worlds, or Aetheryte was hidden
        for (final String abortMode : List.of("offline", "world_change", "hidden")) {
            final AtomicInteger subCounter = new AtomicInteger(700);
            final Player subPlayer = mockPlayer(UUID.randomUUID(), world);
            final TestHarness subHarness = new TestHarness(w -> subCounter.getAndIncrement(), id -> false, false);
            subHarness.onlinePlayers.add(subPlayer);
            final Aetheryte subAetheryte = createAetheryte(UUID.randomUUID(), "SubHub", world, 20);
            subHarness.service.showAetheryte(subAetheryte);

            for (int i = 0; i < PacketEventsHologramService.MAX_RECOVERIES_PER_WINDOW; i++) {
                subHarness.service.handleOutgoingSpawnEntity(
                        subPlayer.getUniqueId(), subPlayer, 702 + (i * 3), Optional.of(UUID.randomUUID()), false);
            }
            final int subCapped = subCounter.get() - 1;
            subHarness.service.handleOutgoingSpawnEntity(
                    subPlayer.getUniqueId(), subPlayer, subCapped, Optional.of(UUID.randomUUID()), false);
            assertThat(subHarness.delayedTasks).hasSize(1);

            switch (abortMode) {
                case "offline" -> when(subPlayer.isOnline()).thenReturn(false);
                case "world_change" -> when(subPlayer.getWorld()).thenReturn(otherWorld);
                case "hidden" -> subHarness.service.hideAetheryteFromPlayer(subPlayer, subAetheryte);
                default -> throw new AssertionError(abortMode);
            }

            final int countBeforeRetry = subCounter.get();
            subHarness.sentPackets.clear();
            subHarness.clock.addAndGet(PacketEventsHologramService.RECOVERY_WINDOW_MS + 1L);
            subHarness.runDelayedTasks();
            assertThat(subCounter.get()).isEqualTo(countBeforeRetry);
            assertThat(spawnsFor(subHarness.sentPackets, subPlayer)).isEmpty();
        }
    }

    @Test
    void concurrentHideAetheryteAndRecoveryNeverResurrectsDeletedAetheryte() throws Exception {
        // Interleaving A: hideAetheryte completes before queued recovery runs
        final World worldA = mockWorld(UUID.randomUUID(), "world");
        final Player playerA = mockPlayer(UUID.randomUUID(), worldA);
        final AtomicInteger counterA = new AtomicInteger(600);
        final TestHarness harnessA = new TestHarness(w -> counterA.getAndIncrement(), id -> false, true);
        harnessA.onlinePlayers.add(playerA);
        final Aetheryte aetheryteA = createAetheryte(UUID.randomUUID(), "DeletedHub", worldA, 10);
        harnessA.service.showAetheryte(aetheryteA);
        harnessA.service.handleOutgoingSpawnEntity(
                playerA.getUniqueId(), playerA, 602, Optional.of(UUID.randomUUID()), false);
        harnessA.sentPackets.clear();
        harnessA.service.hideAetheryte(aetheryteA.id());
        harnessA.runQueuedTasks();
        assertThat(spawnsFor(harnessA.sentPackets, playerA)).isEmpty();
        assertThat(harnessA.service.resolveInteractionTarget(worldA.getUID(), 602)).isEmpty();
        assertThat(harnessA.service.handleIncomingInteract(
                playerA.getUniqueId(), playerA, 602, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND))
                .isFalse();

        // Interleaving B: recovery commits new set while hideAetheryte contends for the same Aetheryte lock
        final World worldB = mockWorld(UUID.randomUUID(), "world");
        final Player playerB = mockPlayer(UUID.randomUUID(), worldB);
        final List<Player> playersB = List.of(playerB);
        final List<SentPacket> packetsB = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger counterB = new AtomicInteger(600);
        final CountDownLatch insideRecoveryAllocation = new CountDownLatch(1);
        final CountDownLatch hideStarted = new CountDownLatch(1);
        final PacketEventsHologramService serviceB = new PacketEventsHologramService(
                48.0,
                VariationRegistry.defaults(),
                Messages.defaults(),
                id -> false,
                LoggerFactory.getLogger(PacketEventsHologramServiceTest.class),
                w -> {
                    final int next = counterB.getAndIncrement();
                    if (next == 603) {
                        insideRecoveryAllocation.countDown();
                        try {
                            hideStarted.await(5, TimeUnit.SECONDS);
                            Thread.sleep(30L);
                        } catch (final InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return next;
                },
                (p, wrapper) -> {
                    packetsB.add(new SentPacket(p, wrapper));
                    return true;
                },
                () -> playersB,
                (p, task) -> task.run(),
                (p, task, delay) -> {},
                () -> 1_000L,
                () -> true,
                false
        );

        final Aetheryte aetheryteB = createAetheryte(UUID.randomUUID(), "RaceHub", worldB, 20);
        serviceB.showAetheryte(aetheryteB);
        packetsB.clear();

        final ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            final Future<?> recoveryFuture = executor.submit(() -> serviceB.handleOutgoingSpawnEntity(
                    playerB.getUniqueId(), playerB, 602, Optional.of(UUID.randomUUID()), false));
            assertThat(insideRecoveryAllocation.await(5, TimeUnit.SECONDS)).isTrue();
            final Future<?> hideFuture = executor.submit(() -> {
                hideStarted.countDown();
                serviceB.hideAetheryte(aetheryteB.id());
            });
            recoveryFuture.get(5, TimeUnit.SECONDS);
            hideFuture.get(5, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        // After hideAetheryte completes, all newly allocated IDs (603..605) must be destroyed and unmapped
        assertThat(serviceB.resolveInteractionTarget(worldB.getUID(), 603)).isEmpty();
        assertThat(serviceB.resolveInteractionTarget(worldB.getUID(), 604)).isEmpty();
        assertThat(serviceB.resolveInteractionTarget(worldB.getUID(), 605)).isEmpty();
        assertThat(serviceB.handleIncomingInteract(
                playerB.getUniqueId(), playerB, 605, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND))
                .isFalse();
        assertThat(destroyedIdsFor(packetsB, playerB)).contains(603, 604, 605);
    }

    @Test
    void concurrentDestroyAllAndRecoveryNeverResurrectsEntities() throws Exception {
        // Interleaving A: destroyAll runs before queued recovery executes
        final World worldA = mockWorld(UUID.randomUUID(), "world");
        final Player playerA = mockPlayer(UUID.randomUUID(), worldA);
        final AtomicInteger counterA = new AtomicInteger(800);
        final TestHarness harnessA = new TestHarness(w -> counterA.getAndIncrement(), id -> false, true);
        harnessA.onlinePlayers.add(playerA);
        final Aetheryte aetheryteA = createAetheryte(UUID.randomUUID(), "ShutdownHub", worldA, 10);
        harnessA.service.showAetheryte(aetheryteA);
        harnessA.service.handleOutgoingSpawnEntity(
                playerA.getUniqueId(), playerA, 802, Optional.of(UUID.randomUUID()), false);
        harnessA.sentPackets.clear();
        harnessA.service.destroyAll();
        harnessA.runQueuedTasks();
        assertThat(spawnsFor(harnessA.sentPackets, playerA)).isEmpty();
        assertThat(harnessA.service.resolveInteractionTarget(worldA.getUID(), 802)).isEmpty();

        // Interleaving B: recovery holds readLock while destroyAll contends on writeLock
        final World worldB = mockWorld(UUID.randomUUID(), "world");
        final Player playerB = mockPlayer(UUID.randomUUID(), worldB);
        final List<Player> playersB = List.of(playerB);
        final List<SentPacket> packetsB = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger counterB = new AtomicInteger(800);
        final CountDownLatch insideRecoveryReadLock = new CountDownLatch(1);
        final CountDownLatch destroyStarted = new CountDownLatch(1);
        final PacketEventsHologramService serviceB = new PacketEventsHologramService(
                48.0,
                VariationRegistry.defaults(),
                Messages.defaults(),
                id -> false,
                LoggerFactory.getLogger(PacketEventsHologramServiceTest.class),
                w -> {
                    final int next = counterB.getAndIncrement();
                    if (next == 803) {
                        insideRecoveryReadLock.countDown();
                        try {
                            destroyStarted.await(5, TimeUnit.SECONDS);
                            Thread.sleep(30L);
                        } catch (final InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return next;
                },
                (p, wrapper) -> {
                    packetsB.add(new SentPacket(p, wrapper));
                    return true;
                },
                () -> playersB,
                (p, task) -> task.run(),
                (p, task, delay) -> {},
                () -> 1_000L,
                () -> true,
                false
        );

        final Aetheryte aetheryteB = createAetheryte(UUID.randomUUID(), "RaceDestroyHub", worldB, 20);
        serviceB.showAetheryte(aetheryteB);
        packetsB.clear();

        final ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            final Future<?> recoveryFuture = executor.submit(() -> serviceB.handleOutgoingSpawnEntity(
                    playerB.getUniqueId(), playerB, 802, Optional.of(UUID.randomUUID()), false));
            assertThat(insideRecoveryReadLock.await(5, TimeUnit.SECONDS)).isTrue();
            final Future<?> destroyFuture = executor.submit(() -> {
                destroyStarted.countDown();
                serviceB.destroyAll();
            });
            recoveryFuture.get(5, TimeUnit.SECONDS);
            destroyFuture.get(5, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        assertThat(serviceB.resolveInteractionTarget(worldB.getUID(), 803)).isEmpty();
        assertThat(serviceB.resolveInteractionTarget(worldB.getUID(), 804)).isEmpty();
        assertThat(serviceB.resolveInteractionTarget(worldB.getUID(), 805)).isEmpty();
        assertThat(serviceB.handleIncomingInteract(
                playerB.getUniqueId(), playerB, 805, InteractAction.INTERACT_AT, InteractionHand.MAIN_HAND))
                .isFalse();
        assertThat(destroyedIdsFor(packetsB, playerB)).contains(803, 804, 805);
    }

    private static PacketSendEvent mockPacketSendEvent(
            final PacketTypeCommon packetType,
            final Player player,
            final @Nullable Object byteBuf,
            final ServerVersion serverVersion,
            final boolean cancelled,
            final @Nullable PacketWrapper<?> lastUsedWrapper
    ) {
        final User user = new User(
                new Object(),
                ConnectionState.PLAY,
                serverVersion.toClientVersion(),
                new UserProfile(player.getUniqueId(), "TestPlayer")
        );
        final PacketSendEvent event = mock(PacketSendEvent.class);
        when(event.getPacketType()).thenReturn(packetType);
        when(event.getUser()).thenReturn(user);
        when(event.getPlayer()).thenReturn(player);
        when(event.getByteBuf()).thenReturn(byteBuf);
        when(event.getServerVersion()).thenReturn(serverVersion);
        when(event.isCancelled()).thenReturn(cancelled);
        doReturn(lastUsedWrapper).when(event).getLastUsedWrapper();
        return event;
    }

    private static TestPacketBuffers.HeapByteBuf prefixedBuffer(final int prefixBytes) {
        final TestPacketBuffers.HeapByteBuf buf = TestPacketBuffers.buffer();
        for (int i = 0; i < prefixBytes; i++) {
            buf.writeByte(0x7F);
        }
        buf.readerIndex(prefixBytes);
        return buf;
    }

    @Test
    void monitorPacketSendSkipsUnrelatedSpawnAndDestroyWithoutDecodingOrMovingReaderIndex() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(100);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, false);
        harness.onlinePlayers.add(player);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Hub", world, 10);
        harness.service.showAetheryte(aetheryte);
        harness.sentPackets.clear();

        // Unrelated SPAWN_ENTITY buffer containing only the leading VarInt entity ID (would fail if full wrapper decoded)
        final TestPacketBuffers.HeapByteBuf spawnBuf = prefixedBuffer(3);
        ByteBufHelper.writeVarInt(spawnBuf, 99_999);
        final PacketSendEvent spawnEvent = mockPacketSendEvent(
                PacketType.Play.Server.SPAWN_ENTITY,
                player,
                spawnBuf,
                ServerVersion.getLatest(),
                false,
                null
        );

        harness.service.handleOutgoingPacketSend(spawnEvent);
        assertThat(spawnBuf.readerIndex()).isEqualTo(3);
        assertThat(harness.sentPackets).isEmpty();
        verify(spawnEvent, never()).setLastUsedWrapper(any());

        // Unrelated DESTROY_ENTITIES buffer with non-zero initial readerIndex
        final TestPacketBuffers.HeapByteBuf destroyBuf = prefixedBuffer(2);
        ByteBufHelper.writeVarInt(destroyBuf, 3);
        ByteBufHelper.writeVarInt(destroyBuf, 88_881);
        ByteBufHelper.writeVarInt(destroyBuf, 88_882);
        ByteBufHelper.writeVarInt(destroyBuf, 88_883);
        final PacketSendEvent destroyEvent = mockPacketSendEvent(
                PacketType.Play.Server.DESTROY_ENTITIES,
                player,
                destroyBuf,
                ServerVersion.getLatest(),
                false,
                null
        );

        harness.service.handleOutgoingPacketSend(destroyEvent);
        assertThat(destroyBuf.readerIndex()).isEqualTo(2);
        assertThat(harness.sentPackets).isEmpty();
        verify(destroyEvent, never()).setLastUsedWrapper(any());
    }

    @Test
    void monitorPacketSendReusesLastUsedWrapperForSpawnAndDestroy() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(100);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, false);
        harness.onlinePlayers.add(player);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Hub", world, 10);
        harness.service.showAetheryte(aetheryte);
        harness.sentPackets.clear();

        // Earlier listener decoded SPAWN_ENTITY and modified entityId to colliding 102; raw buffer has unrelated ID 777
        final TestPacketBuffers.HeapByteBuf staleSpawnBuf = prefixedBuffer(1);
        ByteBufHelper.writeVarInt(staleSpawnBuf, 777);
        final WrapperPlayServerSpawnEntity reusedSpawn = new WrapperPlayServerSpawnEntity(
                102,
                Optional.of(UUID.randomUUID()),
                EntityTypes.ZOMBIE,
                new Vector3d(0.0, 64.0, 0.0),
                0.0f,
                0.0f,
                0.0f,
                0,
                Optional.empty()
        );
        final PacketSendEvent spawnEvent = mockPacketSendEvent(
                PacketType.Play.Server.SPAWN_ENTITY,
                player,
                staleSpawnBuf,
                ServerVersion.getLatest(),
                false,
                reusedSpawn
        );

        harness.service.handleOutgoingPacketSend(spawnEvent);
        assertThat(staleSpawnBuf.readerIndex()).isEqualTo(1);
        assertThat(destroyedIdsFor(harness.sentPackets, player)).containsExactlyInAnyOrder(100, 101);
        assertThat(spawnsFor(harness.sentPackets, player))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(103, 104, 105);
        verify(spawnEvent, never()).getByteBuf();
        verify(spawnEvent, never()).setLastUsedWrapper(any());

        // Earlier listener decoded DESTROY_ENTITIES containing newly spawned 105; raw buffer is null
        harness.sentPackets.clear();
        final WrapperPlayServerDestroyEntities reusedDestroy = new WrapperPlayServerDestroyEntities(105);
        final PacketSendEvent destroyEvent = mockPacketSendEvent(
                PacketType.Play.Server.DESTROY_ENTITIES,
                player,
                null,
                ServerVersion.getLatest(),
                false,
                reusedDestroy
        );

        harness.service.handleOutgoingPacketSend(destroyEvent);
        assertThat(destroyedIdsFor(harness.sentPackets, player)).containsExactlyInAnyOrder(103, 104);
        assertThat(spawnsFor(harness.sentPackets, player))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(106, 107, 108);
        verify(destroyEvent, never()).getByteBuf();
        verify(destroyEvent, never()).setLastUsedWrapper(any());
    }

    @Test
    void monitorPacketSendDetectsSpawnCollisionAndIgnoresOwnSpawnFromRawBuffer() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(100);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, false);
        harness.onlinePlayers.add(player);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Hub", world, 10);
        harness.service.showAetheryte(aetheryte);
        final List<WrapperPlayServerSpawnEntity> initialSpawns = spawnsFor(harness.sentPackets, player);
        final UUID ownInteractionUuid = initialSpawns.get(2).getUUID().orElseThrow();
        harness.sentPackets.clear();

        // Own SPAWN_ENTITY in raw buffer (ID 102 + matching child UUID) must NOT trigger recovery
        final TestPacketBuffers.HeapByteBuf ownSpawnBuf = prefixedBuffer(4);
        ByteBufHelper.writeVarInt(ownSpawnBuf, 102);
        ByteBufHelper.writeLong(ownSpawnBuf, ownInteractionUuid.getMostSignificantBits());
        ByteBufHelper.writeLong(ownSpawnBuf, ownInteractionUuid.getLeastSignificantBits());
        final PacketSendEvent ownSpawnEvent = mockPacketSendEvent(
                PacketType.Play.Server.SPAWN_ENTITY,
                player,
                ownSpawnBuf,
                ServerVersion.getLatest(),
                false,
                null
        );

        harness.service.handleOutgoingPacketSend(ownSpawnEvent);
        assertThat(ownSpawnBuf.readerIndex()).isEqualTo(4);
        assertThat(harness.sentPackets).isEmpty();
        verify(ownSpawnEvent, never()).setLastUsedWrapper(any());

        // External SPAWN_ENTITY in raw buffer (ID 102 + different UUID) must trigger recovery
        final UUID externalUuid = UUID.randomUUID();
        final TestPacketBuffers.HeapByteBuf externalSpawnBuf = prefixedBuffer(2);
        ByteBufHelper.writeVarInt(externalSpawnBuf, 102);
        ByteBufHelper.writeLong(externalSpawnBuf, externalUuid.getMostSignificantBits());
        ByteBufHelper.writeLong(externalSpawnBuf, externalUuid.getLeastSignificantBits());
        final PacketSendEvent externalSpawnEvent = mockPacketSendEvent(
                PacketType.Play.Server.SPAWN_ENTITY,
                player,
                externalSpawnBuf,
                ServerVersion.getLatest(),
                false,
                null
        );

        harness.service.handleOutgoingPacketSend(externalSpawnEvent);
        assertThat(externalSpawnBuf.readerIndex()).isEqualTo(2);
        assertThat(destroyedIdsFor(harness.sentPackets, player)).containsExactlyInAnyOrder(100, 101);
        assertThat(spawnsFor(harness.sentPackets, player))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(103, 104, 105);
        verify(externalSpawnEvent, never()).setLastUsedWrapper(any());
    }

    @Test
    void monitorPacketSendStreamsDestroyEntitiesForSelfDestroyCancelledAndExternalCollision() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(200);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, false);
        harness.onlinePlayers.add(player);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Hub", world, 10);
        harness.service.showAetheryte(aetheryte);

        // Cancelled DESTROY_ENTITIES when pendingSelfDestroys is empty returns early without reading buffer
        harness.sentPackets.clear();
        final PacketSendEvent cancelledNoSelfDestroy = mockPacketSendEvent(
                PacketType.Play.Server.DESTROY_ENTITIES,
                player,
                TestPacketBuffers.buffer(),
                ServerVersion.getLatest(),
                true,
                null
        );
        harness.service.handleOutgoingPacketSend(cancelledNoSelfDestroy);
        verify(cancelledNoSelfDestroy, never()).getByteBuf();
        verify(cancelledNoSelfDestroy, never()).setLastUsedWrapper(any());
        assertThat(harness.sentPackets).isEmpty();

        // refreshPlayer queues pendingSelfDestroys for 200, 201, 202; streaming our own destroy consumes them
        harness.service.refreshPlayer(player, List.of(aetheryte));
        harness.sentPackets.clear();
        final TestPacketBuffers.HeapByteBuf selfDestroyBuf = prefixedBuffer(3);
        ByteBufHelper.writeVarInt(selfDestroyBuf, 3);
        ByteBufHelper.writeVarInt(selfDestroyBuf, 200);
        ByteBufHelper.writeVarInt(selfDestroyBuf, 201);
        ByteBufHelper.writeVarInt(selfDestroyBuf, 202);
        final PacketSendEvent selfDestroyEvent = mockPacketSendEvent(
                PacketType.Play.Server.DESTROY_ENTITIES,
                player,
                selfDestroyBuf,
                ServerVersion.getLatest(),
                false,
                null
        );
        harness.service.handleOutgoingPacketSend(selfDestroyEvent);
        assertThat(selfDestroyBuf.readerIndex()).isEqualTo(3);
        assertThat(harness.sentPackets).isEmpty();
        verify(selfDestroyEvent, never()).setLastUsedWrapper(any());

        // External DESTROY_ENTITIES with unrelated IDs and hologram ID 202 triggers recovery
        final TestPacketBuffers.HeapByteBuf externalDestroyBuf = prefixedBuffer(1);
        ByteBufHelper.writeVarInt(externalDestroyBuf, 3);
        ByteBufHelper.writeVarInt(externalDestroyBuf, 99_991);
        ByteBufHelper.writeVarInt(externalDestroyBuf, 202);
        ByteBufHelper.writeVarInt(externalDestroyBuf, 99_992);
        final PacketSendEvent externalDestroyEvent = mockPacketSendEvent(
                PacketType.Play.Server.DESTROY_ENTITIES,
                player,
                externalDestroyBuf,
                ServerVersion.getLatest(),
                false,
                null
        );
        harness.service.handleOutgoingPacketSend(externalDestroyEvent);
        assertThat(externalDestroyBuf.readerIndex()).isEqualTo(1);
        assertThat(destroyedIdsFor(harness.sentPackets, player)).containsExactlyInAnyOrder(200, 201);
        assertThat(spawnsFor(harness.sentPackets, player))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(203, 204, 205);
        verify(externalDestroyEvent, never()).setLastUsedWrapper(any());
    }

    @Test
    void monitorPacketSendHandlesNullEmptyTruncatedBuffersAndPre118DestroyFallback() {
        final World world = mockWorld(UUID.randomUUID(), "world");
        final Player player = mockPlayer(UUID.randomUUID(), world);
        final AtomicInteger counter = new AtomicInteger(300);
        final TestHarness harness = new TestHarness(w -> counter.getAndIncrement(), id -> false, false);
        harness.onlinePlayers.add(player);

        final Aetheryte aetheryte = createAetheryte(UUID.randomUUID(), "Hub", world, 10);
        harness.service.showAetheryte(aetheryte);
        harness.sentPackets.clear();

        // Null and empty buffers are ignored safely
        harness.service.handleOutgoingPacketSend(mockPacketSendEvent(
                PacketType.Play.Server.SPAWN_ENTITY, player, null, ServerVersion.getLatest(), false, null));
        harness.service.handleOutgoingPacketSend(mockPacketSendEvent(
                PacketType.Play.Server.DESTROY_ENTITIES, player, null, ServerVersion.getLatest(), false, null));
        harness.service.handleOutgoingPacketSend(mockPacketSendEvent(
                PacketType.Play.Server.SPAWN_ENTITY, player, TestPacketBuffers.buffer(), ServerVersion.getLatest(), false, null));
        harness.service.handleOutgoingPacketSend(mockPacketSendEvent(
                PacketType.Play.Server.DESTROY_ENTITIES, player, TestPacketBuffers.buffer(), ServerVersion.getLatest(), false, null));
        assertThat(harness.sentPackets).isEmpty();

        // Truncated VarInt restores readerIndex without throwing
        final TestPacketBuffers.HeapByteBuf truncatedVarInt = prefixedBuffer(2);
        truncatedVarInt.writeByte(0x80);
        harness.service.handleOutgoingPacketSend(mockPacketSendEvent(
                PacketType.Play.Server.SPAWN_ENTITY, player, truncatedVarInt, ServerVersion.getLatest(), false, null));
        assertThat(truncatedVarInt.readerIndex()).isEqualTo(2);
        assertThat(harness.sentPackets).isEmpty();

        // Truncated SPAWN_ENTITY UUID (matching hologram ID 302 but only 4 bytes left) restores readerIndex and does not recover
        final TestPacketBuffers.HeapByteBuf truncatedUuid = prefixedBuffer(1);
        ByteBufHelper.writeVarInt(truncatedUuid, 302);
        truncatedUuid.writeInt(0x12345678);
        harness.service.handleOutgoingPacketSend(mockPacketSendEvent(
                PacketType.Play.Server.SPAWN_ENTITY, player, truncatedUuid, ServerVersion.getLatest(), false, null));
        assertThat(truncatedUuid.readerIndex()).isEqualTo(1);
        assertThat(harness.sentPackets).isEmpty();

        // Truncated DESTROY_ENTITIES (count=5, only 1 unrelated ID present) restores readerIndex without throwing
        final TestPacketBuffers.HeapByteBuf truncatedDestroy = prefixedBuffer(2);
        ByteBufHelper.writeVarInt(truncatedDestroy, 5);
        ByteBufHelper.writeVarInt(truncatedDestroy, 99_999);
        harness.service.handleOutgoingPacketSend(mockPacketSendEvent(
                PacketType.Play.Server.DESTROY_ENTITIES, player, truncatedDestroy, ServerVersion.getLatest(), false, null));
        assertThat(truncatedDestroy.readerIndex()).isEqualTo(2);
        assertThat(harness.sentPackets).isEmpty();

        // Pre-1.18 DESTROY_ENTITIES (V_1_17 single VarInt without count prefix) falls back to WrapperPlayServerDestroyEntities
        final TestPacketBuffers.HeapByteBuf v117DestroyBuf = TestPacketBuffers.buffer();
        ByteBufHelper.writeVarInt(v117DestroyBuf, 302);
        final PacketSendEvent v117Event = mockPacketSendEvent(
                PacketType.Play.Server.DESTROY_ENTITIES,
                player,
                v117DestroyBuf,
                ServerVersion.V_1_17,
                false,
                null
        );
        harness.service.handleOutgoingPacketSend(v117Event);
        assertThat(destroyedIdsFor(harness.sentPackets, player)).containsExactlyInAnyOrder(300, 301);
        assertThat(spawnsFor(harness.sentPackets, player))
                .extracting(WrapperPlayServerSpawnEntity::getEntityId)
                .containsExactly(303, 304, 305);
        verify(v117Event).setLastUsedWrapper(any(WrapperPlayServerDestroyEntities.class));
    }
}
