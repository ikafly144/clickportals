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
package net.sabafly.clickportals.aetheryte;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Marker;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AetheryteRegistryTest {

    private static final UUID WORLD_ID = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
    private static final String WORLD_NAME = "world";

    private AetheryteRegistry registry;
    private World world;
    private PersistentDataContainer worldPdc;
    private Map<NamespacedKey, Object> worldPdcStore;

    @BeforeEach
    void setUp() {
        registry = new AetheryteRegistry();
        worldPdcStore = new HashMap<>();
        worldPdc = AetheryteDataTypeTest.createInMemoryContainer(worldPdcStore);
        world = mock(World.class);
        when(world.getUID()).thenReturn(WORLD_ID);
        when(world.getName()).thenReturn(WORLD_NAME);
        when(world.getPersistentDataContainer()).thenReturn(worldPdc);
    }

    @Test
    void registerLookupAndUnregisterUpdatesIndexAndWorldPdc() {
        final Aetheryte first = new Aetheryte(
                UUID.randomUUID(),
                "グリダニア",
                WORLD_ID,
                WORLD_NAME,
                10,
                70,
                20,
                UUID.randomUUID(),
                1000L
        );
        final Aetheryte second = new Aetheryte(
                UUID.randomUUID(),
                "リムサ・ロミンサ",
                WORLD_ID,
                WORLD_NAME,
                -50,
                65,
                120,
                UUID.randomUUID(),
                2000L
        );

        registry.register(world, first);
        registry.register(world, second);

        assertThat(registry.getById(first.id())).contains(first);
        assertThat(registry.getByPosition(world, 10, 70, 20)).contains(first);
        assertThat(registry.getByPosition(world, -50, 65, 120)).contains(second);
        assertThat(registry.getAll()).containsExactly(first, second);
        assertThat(worldPdcStore).containsKey(AetheryteRegistry.WORLD_AETHERYTES_KEY);

        // Reload into a fresh registry from the World PDC
        final AetheryteRegistry reloaded = new AetheryteRegistry();
        final List<Aetheryte> loadedList = reloaded.loadWorld(world);
        assertThat(loadedList).containsExactly(first, second);
        assertThat(reloaded.getByPosition(world, 10, 70, 20)).contains(first);

        // Unregister first and verify
        assertThat(registry.unregister(world, first.id())).contains(first);
        assertThat(registry.getById(first.id())).isEmpty();
        assertThat(registry.getByPosition(world, 10, 70, 20)).isEmpty();
        assertThat(registry.getAll()).containsExactly(second);

        // Unregister second and verify PDC key is cleaned up
        assertThat(registry.unregister(world, second.id())).contains(second);
        assertThat(registry.getAll()).isEmpty();
        assertThat(worldPdcStore).doesNotContainKey(AetheryteRegistry.WORLD_AETHERYTES_KEY);
    }

    @Test
    void markerEntityPdcStoresAndReadsAetheryteData() {
        final Marker marker = mock(Marker.class);
        final PersistentDataContainer markerPdc = AetheryteDataTypeTest.createInMemoryContainer(new HashMap<>());
        when(marker.getPersistentDataContainer()).thenReturn(markerPdc);

        final Aetheryte aetheryte = new Aetheryte(
                UUID.randomUUID(),
                "ウルダハ",
                WORLD_ID,
                WORLD_NAME,
                0,
                64,
                0,
                UUID.randomUUID(),
                500L
        );

        assertThat(AetheryteRegistry.isAetheryteEntity(marker)).isFalse();
        AetheryteRegistry.writeMarkerData(marker, aetheryte);
        assertThat(AetheryteRegistry.isAetheryteEntity(marker)).isTrue();
        assertThat(AetheryteRegistry.readMarkerData(marker)).contains(aetheryte);
    }

    @Test
    void distanceToComputesEuclideanDistanceInSameWorldAndEmptyAcrossWorlds() {
        final Aetheryte origin = new Aetheryte(
                UUID.randomUUID(),
                "起点",
                WORLD_ID,
                WORLD_NAME,
                0,
                64,
                0,
                UUID.randomUUID(),
                100L
        );
        final Aetheryte sameWorldTarget = new Aetheryte(
                UUID.randomUUID(),
                "同ワールド先",
                WORLD_ID,
                WORLD_NAME,
                30,
                64,
                40,
                UUID.randomUUID(),
                200L
        );
        final Aetheryte crossWorldTarget = new Aetheryte(
                UUID.randomUUID(),
                "別ワールド先",
                UUID.randomUUID(),
                "world_nether",
                30,
                64,
                40,
                UUID.randomUUID(),
                300L
        );

        assertThat(origin.distanceTo(sameWorldTarget)).hasValueCloseTo(50.0, within(0.001));
        assertThat(origin.distanceTo(crossWorldTarget)).isEmpty();
    }

    @Test
    void unloadWorldRemovesOnlyTargetWorldEntries() {
        final UUID secondWorldId = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
        final PersistentDataContainer secondPdc = AetheryteDataTypeTest.createInMemoryContainer(new HashMap<>());
        final World secondWorld = mock(World.class);
        when(secondWorld.getUID()).thenReturn(secondWorldId);
        when(secondWorld.getName()).thenReturn("world_nether");
        when(secondWorld.getPersistentDataContainer()).thenReturn(secondPdc);

        final Aetheryte overworldAetheryte = new Aetheryte(
                UUID.randomUUID(),
                "オーバーワールド拠点",
                WORLD_ID,
                WORLD_NAME,
                0,
                64,
                0,
                UUID.randomUUID(),
                100L
        );
        final Aetheryte netherAetheryte = new Aetheryte(
                UUID.randomUUID(),
                "ネザーゲート前",
                secondWorldId,
                "world_nether",
                10,
                80,
                10,
                UUID.randomUUID(),
                200L
        );

        registry.register(world, overworldAetheryte);
        registry.register(secondWorld, netherAetheryte);

        registry.unloadWorld(WORLD_ID);

        assertThat(registry.getById(overworldAetheryte.id())).isEmpty();
        assertThat(registry.getByPosition(world, 0, 64, 0)).isEmpty();
        assertThat(registry.getById(netherAetheryte.id())).contains(netherAetheryte);
        assertThat(registry.getAll()).containsExactly(netherAetheryte);
    }

    @Test
    void tryRegisterEnforcesGlobalAndVariationLimitsAndOwnerCounts() {
        final UUID owner = UUID.randomUUID();
        final Aetheryte a1 = new Aetheryte(
                UUID.randomUUID(), "One", WORLD_ID, WORLD_NAME, 0, 64, 0, owner, 100L, "small"
        );
        final Aetheryte a2 = new Aetheryte(
                UUID.randomUUID(), "Two", WORLD_ID, WORLD_NAME, 10, 64, 0, owner, 200L, "small"
        );
        final Aetheryte a3 = new Aetheryte(
                UUID.randomUUID(), "Three", WORLD_ID, WORLD_NAME, 20, 64, 0, owner, 300L, "large"
        );
        final Aetheryte duplicatePos = new Aetheryte(
                UUID.randomUUID(), "Dup", WORLD_ID, WORLD_NAME, 0, 64, 0, owner, 400L, "large"
        );

        assertThat(registry.tryRegister(world, a1, 2, 1))
                .isEqualTo(AetheryteRegistry.RegistrationOutcome.REGISTERED);
        assertThat(registry.countByOwner(owner)).isEqualTo(1);
        assertThat(registry.countByOwnerAndVariation(owner, "small")).isEqualTo(1);

        // Same position rejected
        assertThat(registry.tryRegister(world, duplicatePos, -1, -1))
                .isEqualTo(AetheryteRegistry.RegistrationOutcome.ALREADY_EXISTS);

        // Variation limit (1 for "small") reached
        assertThat(registry.tryRegister(world, a2, 5, 1))
                .isEqualTo(AetheryteRegistry.RegistrationOutcome.VARIATION_LIMIT_REACHED);

        // Different variation ("large") succeeds under global limit 2
        assertThat(registry.tryRegister(world, a3, 2, 1))
                .isEqualTo(AetheryteRegistry.RegistrationOutcome.REGISTERED);
        assertThat(registry.countByOwner(owner)).isEqualTo(2);

        // Now global limit 2 is reached
        assertThat(registry.tryRegister(world, a2, 2, -1))
                .isEqualTo(AetheryteRegistry.RegistrationOutcome.GLOBAL_LIMIT_REACHED);
    }

    @Test
    void getByChunkReturnsAetherytesInTargetChunk() {
        final Aetheryte a1 = new Aetheryte(UUID.randomUUID(), "Chunk0_0", WORLD_ID, WORLD_NAME, 5, 64, 5, UUID.randomUUID(), 100L);
        final Aetheryte a2 = new Aetheryte(UUID.randomUUID(), "Chunk0_0_b", WORLD_ID, WORLD_NAME, 15, 64, 15, UUID.randomUUID(), 200L);
        final Aetheryte a3 = new Aetheryte(UUID.randomUUID(), "Chunk1_0", WORLD_ID, WORLD_NAME, 20, 64, 5, UUID.randomUUID(), 300L);

        registry.register(world, a1);
        registry.register(world, a2);
        registry.register(world, a3);

        // Chunk (0, 0)
        assertThat(registry.getByChunk(WORLD_ID, 0, 0)).containsExactlyInAnyOrder(a1, a2);
        // Chunk (1, 0)
        assertThat(registry.getByChunk(world, 1, 0)).containsExactly(a3);
        // Empty chunk (2, 2)
        assertThat(registry.getByChunk(WORLD_ID, 2, 2)).isEmpty();

        // After unregister
        registry.unregister(world, a1.id());
        assertThat(registry.getByChunk(WORLD_ID, 0, 0)).containsExactly(a2);
    }

    @Test
    void findWithinDistanceFindsClosestAetheryteInSameWorld() {
        final Aetheryte a1 = new Aetheryte(UUID.randomUUID(), "Origin", WORLD_ID, WORLD_NAME, 100, 64, 100, UUID.randomUUID(), 100L);
        registry.register(world, a1);

        // Within 10 blocks (dx=3, dy=4, dz=0 -> dist=5.0)
        assertThat(registry.findWithinDistance(WORLD_ID, 103, 68, 100, 10.0)).contains(a1);
        // Exactly 5.0 blocks (distSq == 25, threshold 5.0 is exclusive)
        assertThat(registry.findWithinDistance(WORLD_ID, 103, 68, 100, 5.0)).isEmpty();
        // Outside 4.0 blocks
        assertThat(registry.findWithinDistance(WORLD_ID, 103, 68, 100, 4.0)).isEmpty();

        // Different world
        final UUID otherWorldId = UUID.randomUUID();
        assertThat(registry.findWithinDistance(otherWorldId, 100, 64, 100, 50.0)).isEmpty();
    }

    @Test
    void tryRegisterEnforcesMinDistance() {
        final UUID owner = UUID.randomUUID();
        final Aetheryte existing = new Aetheryte(UUID.randomUUID(), "Existing", WORLD_ID, WORLD_NAME, 100, 64, 100, owner, 100L);
        registry.register(world, existing);

        // Attempt placement at distance 30 when minDistance is 50 -> TOO_CLOSE
        final Aetheryte tooClose = new Aetheryte(UUID.randomUUID(), "TooClose", WORLD_ID, WORLD_NAME, 130, 64, 100, owner, 200L);
        assertThat(registry.tryRegister(world, tooClose, -1, -1, 50.0))
                .isEqualTo(AetheryteRegistry.RegistrationOutcome.TOO_CLOSE);

        // Attempt placement at distance 60 when minDistance is 50 -> REGISTERED
        final Aetheryte farEnough = new Aetheryte(UUID.randomUUID(), "FarEnough", WORLD_ID, WORLD_NAME, 160, 64, 100, owner, 300L);
        assertThat(registry.tryRegister(world, farEnough, -1, -1, 50.0))
                .isEqualTo(AetheryteRegistry.RegistrationOutcome.REGISTERED);
    }

    @Test
    void reRegisterAetheryteReplacesOldChunkIndexEntry() {
        final UUID aetheryteId = UUID.randomUUID();
        final UUID owner = UUID.randomUUID();
        // Initial registration at block (10, 64, 10) -> chunk (0, 0)
        final Aetheryte initial = new Aetheryte(aetheryteId, "Initial", WORLD_ID, WORLD_NAME, 10, 64, 10, owner, 100L);
        registry.register(world, initial);

        assertThat(registry.getByChunk(WORLD_ID, 0, 0)).containsExactly(initial);

        // Re-register same UUID at block (32, 64, 32) -> chunk (2, 2)
        final Aetheryte updated = new Aetheryte(aetheryteId, "Updated", WORLD_ID, WORLD_NAME, 32, 64, 32, owner, 200L);
        registry.register(world, updated);

        // Old chunk index must no longer contain the Aetheryte
        assertThat(registry.getByChunk(WORLD_ID, 0, 0)).isEmpty();
        // New chunk index must contain updated Aetheryte
        assertThat(registry.getByChunk(WORLD_ID, 2, 2)).containsExactly(updated);

        // Unregister removes from new chunk cleanly
        registry.unregister(world, aetheryteId);
        assertThat(registry.getByChunk(WORLD_ID, 2, 2)).isEmpty();
    }

    @Test
    void reRegisterAetheryteDoesNotRemoveDifferentAetheryteAtOldPosition() {
        final UUID owner = UUID.randomUUID();
        final UUID idA = UUID.randomUUID();
        final UUID idB = UUID.randomUUID();
        final Aetheryte aetheryteA = new Aetheryte(idA, "A", WORLD_ID, WORLD_NAME, 10, 64, 10, owner, 100L);
        final Aetheryte aetheryteB = new Aetheryte(idB, "B", WORLD_ID, WORLD_NAME, 10, 64, 10, owner, 200L);

        registry.register(world, aetheryteA);
        // Another Aetheryte B is registered at the same position (10, 64, 10)
        registry.register(world, aetheryteB);

        // Now A is moved/re-registered to a new position (50, 64, 50)
        final Aetheryte movedA = new Aetheryte(idA, "A", WORLD_ID, WORLD_NAME, 50, 64, 50, owner, 300L);
        registry.register(world, movedA);

        // B's position index at (10, 64, 10) must NOT be deleted when A moves
        assertThat(registry.getByPosition(world, 10, 64, 10)).contains(aetheryteB);
        assertThat(registry.getByPosition(world, 50, 64, 50)).contains(movedA);
    }

    @Test
    void updateAtomicallyUpdatesAllIndicesAndWorldPdc() {
        final UUID id = UUID.randomUUID();
        final UUID oldOwner = UUID.randomUUID();
        final UUID newOwner = UUID.randomUUID();
        final Aetheryte initial = new Aetheryte(id, "OldName", WORLD_ID, WORLD_NAME, 16, 64, 32, oldOwner, 100L, "default", "Alice");
        registry.register(world, initial);

        final var updatedOpt = registry.update(world, id, a -> a.withName("NewName").withOwner(newOwner, "Bob").withVariation("grand"));
        assertThat(updatedOpt).isPresent();
        final Aetheryte updated = updatedOpt.get();
        assertThat(updated.name()).isEqualTo("NewName");
        assertThat(updated.ownerId()).isEqualTo(newOwner);
        assertThat(updated.ownerName()).isEqualTo("Bob");
        assertThat(updated.variation()).isEqualTo("grand");

        assertThat(registry.getById(id)).contains(updated);
        assertThat(registry.getByPosition(world, 16, 64, 32)).contains(updated);
        assertThat(registry.getByChunk(WORLD_ID, 1, 2)).containsExactly(updated);

        final AetheryteRegistry reloaded = new AetheryteRegistry();
        assertThat(reloaded.loadWorld(world)).containsExactly(updated);
    }

    @Test
    void loadWorldBatchesMultiNetworkHubGroupingInDeterministicOrder() {
        final UUID owner = UUID.randomUUID();
        final UUID hub1 = UUID.randomUUID();
        final UUID hub2 = UUID.randomUUID();
        final UUID hub3 = UUID.randomUUID();
        final List<UUID> hubs = List.of(hub1, hub2, hub3);

        final List<AetheryteNetwork> storedNetworks = new ArrayList<>();
        // Store in descending timestamp order to verify sorting
        for (int i = 29; i >= 0; i--) {
            final UUID hubId = hubs.get(i % hubs.size());
            storedNetworks.add(new AetheryteNetwork(
                    UUID.randomUUID(),
                    String.format("Net-%02d", i),
                    WORLD_ID,
                    WORLD_NAME,
                    owner,
                    "Owner",
                    1_000L + i,
                    AetheryteVisibility.PUBLIC,
                    Set.of(),
                    hubId
            ));
        }
        worldPdc.set(
                AetheryteRegistry.WORLD_NETWORKS_KEY,
                PersistentDataType.LIST.listTypeFrom(AetheryteNetworkDataType.INSTANCE),
                storedNetworks
        );

        final AetheryteRegistry fresh = new AetheryteRegistry();
        fresh.loadWorld(world);

        assertThat(fresh.getAllNetworks()).hasSize(30);
        assertThat(fresh.getNetworksByWorld(WORLD_ID)).hasSize(30);
        for (final UUID hubId : hubs) {
            final List<AetheryteNetwork> hubNets = fresh.getNetworksByHub(hubId);
            assertThat(hubNets).hasSize(10);
            assertThat(hubNets).isSameAs(fresh.getNetworksByHub(hubId));
            for (int i = 1; i < hubNets.size(); i++) {
                assertThat(hubNets.get(i - 1).createdAt()).isLessThan(hubNets.get(i).createdAt());
            }
        }

        fresh.unloadWorld(WORLD_ID);
        for (final UUID hubId : hubs) {
            assertThat(fresh.getNetworksByHub(hubId)).isEmpty();
        }
        assertThat(fresh.getAllNetworks()).isEmpty();
    }

    @Test
    void incrementalSortedCachesMaintainOrderAndReferenceIdentityAcrossMutations() {
        final UUID world2Id = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
        final Map<NamespacedKey, Object> world2Pdc = new HashMap<>();
        final World world2 = mockWorld(world2Id, "world_nether", world2Pdc);
        final UUID owner = UUID.randomUUID();

        final Aetheryte aLate = new Aetheryte(UUID.randomUUID(), "Charlie", WORLD_ID, WORLD_NAME, 30, 64, 0, owner, 300L);
        final Aetheryte aEarlyB = new Aetheryte(UUID.randomUUID(), "Bravo", WORLD_ID, WORLD_NAME, 20, 64, 0, owner, 100L);
        final Aetheryte aEarlyA = new Aetheryte(UUID.randomUUID(), "Alpha", WORLD_ID, WORLD_NAME, 10, 64, 0, owner, 100L);
        final Aetheryte aOtherWorld = new Aetheryte(UUID.randomUUID(), "Nether", world2Id, "world_nether", 5, 64, 0, owner, 200L);

        registry.register(world, aLate);
        registry.register(world, aEarlyB);
        registry.register(world, aEarlyA);
        registry.register(world2, aOtherWorld);

        final List<Aetheryte> allRef = registry.getAll();
        final List<Aetheryte> world1Ref = registry.getByWorld(WORLD_ID);
        assertThat(allRef).containsExactly(aEarlyA, aEarlyB, aOtherWorld, aLate);
        assertThat(world1Ref).containsExactly(aEarlyA, aEarlyB, aLate);
        assertThat(registry.getAll()).isSameAs(allRef);
        assertThat(registry.getByWorld(WORLD_ID)).isSameAs(world1Ref);

        // Rename aEarlyB to "Aardvark" so it sorts before "Alpha"
        final Aetheryte renamed = registry.update(world, aEarlyB.id(), a -> a.withName("Aardvark")).orElseThrow();
        assertThat(registry.getByWorld(WORLD_ID)).containsExactly(renamed, aEarlyA, aLate);
        assertThat(registry.getAll()).containsExactly(renamed, aEarlyA, aOtherWorld, aLate);

        // Move aLate from world1 to world2
        final Aetheryte moved = registry.update(world, aLate.id(), a -> new Aetheryte(
                a.id(), a.name(), world2Id, "world_nether", a.blockX(), a.blockY(), a.blockZ(), a.ownerId(), a.createdAt()
        )).orElseThrow();
        assertThat(registry.getByWorld(WORLD_ID)).containsExactly(renamed, aEarlyA);
        assertThat(registry.getByWorld(world2Id)).containsExactly(aOtherWorld, moved);
        assertThat(registry.getAll()).containsExactly(renamed, aEarlyA, aOtherWorld, moved);

        // Network incremental cache order + hub move
        final AetheryteNetwork net2 = new AetheryteNetwork(
                UUID.randomUUID(), "NetB", WORLD_ID, WORLD_NAME, owner, "Owner", 200L, AetheryteVisibility.PUBLIC, Set.of(), renamed.id()
        );
        final AetheryteNetwork net1 = new AetheryteNetwork(
                UUID.randomUUID(), "NetA", WORLD_ID, WORLD_NAME, owner, "Owner", 100L, AetheryteVisibility.PUBLIC, Set.of(), renamed.id()
        );
        registry.registerNetwork(world, net2);
        registry.registerNetwork(world, net1);
        final List<AetheryteNetwork> hubRef = registry.getNetworksByHub(renamed.id());
        assertThat(hubRef).containsExactly(net1, net2);
        assertThat(registry.getNetworksByHub(renamed.id())).isSameAs(hubRef);

        final AetheryteNetwork movedNet = registry.updateNetwork(world, net1.id(), n -> n.withHubAetheryteId(aEarlyA.id())).orElseThrow();
        assertThat(registry.getNetworksByHub(renamed.id())).containsExactly(net2);
        assertThat(registry.getNetworksByHub(aEarlyA.id())).containsExactly(movedNet);

        registry.unregisterNetwork(world, movedNet.id());
        assertThat(registry.getNetworksByHub(aEarlyA.id())).isEmpty();
        assertThat(registry.getAllNetworks()).containsExactly(net2);
    }

    @Test
    void coalescedDirtyWorldFlushHandlesUnloadDisableAndUnloadedWorldsSafely() {
        final UUID world2Id = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
        final Map<NamespacedKey, Object> world2Pdc = new HashMap<>();
        final World world2 = mockWorld(world2Id, "world_nether", world2Pdc);

        final Map<UUID, World> activeWorlds = new ConcurrentHashMap<>();
        activeWorlds.put(WORLD_ID, world);
        activeWorlds.put(world2Id, world2);
        final List<Runnable> scheduledFlushes = new ArrayList<>();

        final AetheryteRegistry coalesced = new AetheryteRegistry(scheduledFlushes::add, activeWorlds::get);
        final UUID owner = UUID.randomUUID();
        final Aetheryte a1 = new Aetheryte(UUID.randomUUID(), "A1", WORLD_ID, WORLD_NAME, 1, 64, 1, owner, 100L);
        final Aetheryte a2 = new Aetheryte(UUID.randomUUID(), "A2", WORLD_ID, WORLD_NAME, 2, 64, 2, owner, 200L);
        final Aetheryte b1 = new Aetheryte(UUID.randomUUID(), "B1", world2Id, "world_nether", 3, 64, 3, owner, 300L);

        coalesced.register(world, a1);
        coalesced.register(world, a2);
        coalesced.register(world2, b1);

        // Multiple mutations across worlds coalesce into a single scheduled flush
        assertThat(scheduledFlushes).hasSize(1);
        assertThat(worldPdcStore).doesNotContainKey(AetheryteRegistry.WORLD_AETHERYTES_KEY);
        assertThat(world2Pdc).doesNotContainKey(AetheryteRegistry.WORLD_AETHERYTES_KEY);

        // Running the scheduled flush persists both worlds
        scheduledFlushes.remove(0).run();
        assertThat(new AetheryteRegistry().loadWorld(world)).containsExactly(a1, a2);
        assertThat(new AetheryteRegistry().loadWorld(world2)).containsExactly(b1);

        // Pending mutation flushed synchronously before world unload
        final Aetheryte a3 = new Aetheryte(UUID.randomUUID(), "A3", WORLD_ID, WORLD_NAME, 4, 64, 4, owner, 400L);
        coalesced.register(world, a3);
        assertThat(scheduledFlushes).hasSize(1);
        coalesced.flushWorld(world);
        coalesced.unloadWorld(WORLD_ID);
        activeWorlds.remove(WORLD_ID);
        assertThat(new AetheryteRegistry().loadWorld(world)).containsExactly(a1, a2, a3);

        // Running the stale scheduled task after unload does not overwrite or throw
        scheduledFlushes.remove(0).run();
        assertThat(new AetheryteRegistry().loadWorld(world)).containsExactly(a1, a2, a3);

        // Pending mutation flushed synchronously on disable before clear()
        final Aetheryte b2 = new Aetheryte(UUID.randomUUID(), "B2", world2Id, "world_nether", 5, 64, 5, owner, 500L);
        coalesced.register(world2, b2);
        assertThat(scheduledFlushes).hasSize(1);
        coalesced.flushDirtyWorlds();
        coalesced.clear();
        assertThat(new AetheryteRegistry().loadWorld(world2)).containsExactly(b1, b2);

        // World becoming unloaded before scheduled flush runs is skipped safely without throwing
        final Aetheryte b3 = new Aetheryte(UUID.randomUUID(), "B3", world2Id, "world_nether", 6, 64, 6, owner, 600L);
        coalesced.register(world2, b3);
        activeWorlds.remove(world2Id);
        while (!scheduledFlushes.isEmpty()) {
            scheduledFlushes.remove(0).run();
        }
        // PDC remains at b1, b2 because world2 was unloaded before the scheduled flush ran
        assertThat(new AetheryteRegistry().loadWorld(world2)).containsExactly(b1, b2);
    }

    @Test
    void crossWorldUpdateAndHubCascadeMarkAllTouchedWorldsDirty() {
        final UUID world2Id = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
        final Map<NamespacedKey, Object> world2Pdc = new HashMap<>();
        final World world2 = mockWorld(world2Id, "world_nether", world2Pdc);
        final Map<UUID, World> activeWorlds = Map.of(WORLD_ID, world, world2Id, world2);
        final List<Runnable> scheduledFlushes = new ArrayList<>();
        final AetheryteRegistry coalesced = new AetheryteRegistry(scheduledFlushes::add, activeWorlds::get);
        final UUID owner = UUID.randomUUID();

        // Cross-world update moves Aetheryte from world1 to world2
        final Aetheryte mover = new Aetheryte(UUID.randomUUID(), "Mover", WORLD_ID, WORLD_NAME, 10, 64, 10, owner, 100L);
        coalesced.register(world, mover);
        coalesced.flushDirtyWorlds();
        scheduledFlushes.clear();

        coalesced.update(world, mover.id(), a -> new Aetheryte(
                a.id(), a.name(), world2Id, "world_nether", 20, 64, 20, a.ownerId(), a.createdAt()
        ));
        coalesced.flushDirtyWorlds();
        assertThat(new AetheryteRegistry().loadWorld(world)).isEmpty();
        assertThat(new AetheryteRegistry().loadWorld(world2)).hasSize(1);

        // Cross-world Hub cascade removes hub in world1 and child in world2
        final Aetheryte hub = new Aetheryte(UUID.randomUUID(), "Hub", WORLD_ID, WORLD_NAME, 0, 64, 0, owner, 200L);
        coalesced.register(world, hub);
        final AetheryteNetwork net = new AetheryteNetwork(
                UUID.randomUUID(), "HubNet", WORLD_ID, WORLD_NAME, owner, "Owner", 201L, AetheryteVisibility.PUBLIC, Set.of(), hub.id()
        );
        coalesced.registerNetwork(world, net);
        final Aetheryte crossWorldChild = new Aetheryte(
                UUID.randomUUID(), "ChildInW2", world2Id, "world_nether", 50, 64, 50, owner, 202L,
                Aetheryte.DEFAULT_VARIATION, "Owner", AetheryteVisibility.PUBLIC, Set.of(), net.id()
        );
        coalesced.register(world2, crossWorldChild);
        coalesced.flushDirtyWorlds();

        final var cascade = coalesced.unregisterHubCascade(world, hub.id()).orElseThrow();
        assertThat(cascade.removedChildren()).containsExactly(crossWorldChild);
        coalesced.flushDirtyWorlds();

        assertThat(new AetheryteRegistry().loadWorld(world)).isEmpty();
        assertThat(new AetheryteRegistry().loadWorld(world2)).extracting(Aetheryte::id).containsExactly(mover.id());
    }

    @Test
    void concurrentCrossWorldWritesMaintainConsistentStateAndPdc() throws Exception {
        final int workerCount = 4;
        final int perWorldWrites = 25;
        final int sharedWorldWrites = 10;
        final List<World> workerWorlds = new ArrayList<>();
        for (int i = 0; i < workerCount; i++) {
            workerWorlds.add(mockWorld(UUID.randomUUID(), "worker_world_" + i, new HashMap<>()));
        }

        final AetheryteRegistry concurrentRegistry = new AetheryteRegistry();
        final ExecutorService executor = Executors.newFixedThreadPool(workerCount);
        final CountDownLatch startLatch = new CountDownLatch(1);
        final List<Future<?>> futures = new ArrayList<>();
        try {
            for (int w = 0; w < workerCount; w++) {
                final int workerIndex = w;
                final World workerWorld = workerWorlds.get(w);
                final UUID owner = UUID.randomUUID();
                futures.add(executor.submit(() -> {
                    startLatch.await();
                    for (int i = 0; i < perWorldWrites; i++) {
                        final Aetheryte entry = new Aetheryte(
                                UUID.randomUUID(),
                                "W" + workerIndex + "_" + i,
                                workerWorld.getUID(),
                                workerWorld.getName(),
                                i * 10,
                                64,
                                workerIndex * 10,
                                owner,
                                1_000L + (long) i * workerCount + workerIndex
                        );
                        assertThat(concurrentRegistry.tryRegister(workerWorld, entry, -1, -1, 0.0))
                                .isEqualTo(AetheryteRegistry.RegistrationOutcome.REGISTERED);
                    }
                    for (int i = 0; i < sharedWorldWrites; i++) {
                        final Aetheryte sharedEntry = new Aetheryte(
                                UUID.randomUUID(),
                                "S" + workerIndex + "_" + i,
                                WORLD_ID,
                                WORLD_NAME,
                                workerIndex * 100 + i,
                                64,
                                0,
                                owner,
                                5_000L + (long) i * workerCount + workerIndex
                        );
                        assertThat(concurrentRegistry.tryRegister(world, sharedEntry, -1, -1, 0.0))
                                .isEqualTo(AetheryteRegistry.RegistrationOutcome.REGISTERED);
                    }
                    return null;
                }));
            }
            startLatch.countDown();
            for (final Future<?> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }

        final int expectedTotal = workerCount * (perWorldWrites + sharedWorldWrites);
        assertThat(concurrentRegistry.getAll()).hasSize(expectedTotal);
        assertThat(concurrentRegistry.getByWorld(WORLD_ID)).hasSize(workerCount * sharedWorldWrites);
        assertThat(new AetheryteRegistry().loadWorld(world)).hasSize(workerCount * sharedWorldWrites);

        for (final World workerWorld : workerWorlds) {
            assertThat(concurrentRegistry.getByWorld(workerWorld.getUID())).hasSize(perWorldWrites);
            assertThat(new AetheryteRegistry().loadWorld(workerWorld)).hasSize(perWorldWrites);
        }
    }

    private static World mockWorld(final UUID id, final String name, final Map<NamespacedKey, Object> pdcStore) {
        final PersistentDataContainer pdc = AetheryteDataTypeTest.createInMemoryContainer(pdcStore);
        final World mocked = mock(World.class);
        when(mocked.getUID()).thenReturn(id);
        when(mocked.getName()).thenReturn(name);
        when(mocked.getPersistentDataContainer()).thenReturn(pdc);
        return mocked;
    }

    @Test
    void getByChunkReturnsCopyFreeUnmodifiableSnapshotsThatUpdateOnMutation() {
        final UUID owner = UUID.randomUUID();
        final Aetheryte first = new Aetheryte(
                UUID.randomUUID(), "First", WORLD_ID, WORLD_NAME, 2, 64, 3, owner, 100L);
        final Aetheryte second = new Aetheryte(
                UUID.randomUUID(), "Second", WORLD_ID, WORLD_NAME, 5, 64, 7, owner, 200L);

        assertThat(registry.getByChunk(WORLD_ID, 0, 0)).isSameAs(List.of());

        registry.register(world, first);
        final List<Aetheryte> snap1 = registry.getByChunk(WORLD_ID, 0, 0);
        final List<Aetheryte> snap2 = registry.getByChunk(WORLD_ID, 0, 0);
        assertThat(snap1).isSameAs(snap2).containsExactly(first);
        assertThatThrownBy(() -> snap1.add(second)).isInstanceOf(UnsupportedOperationException.class);

        registry.register(world, second);
        final List<Aetheryte> snap3 = registry.getByChunk(WORLD_ID, 0, 0);
        assertThat(snap3).isNotSameAs(snap1).containsExactly(first, second);
        assertThat(snap1).containsExactly(first);
        assertThat(registry.getByChunk(WORLD_ID, 0, 0)).isSameAs(snap3);
        assertThatThrownBy(() -> snap3.remove(0)).isInstanceOf(UnsupportedOperationException.class);

        registry.unregister(world, first.id());
        final List<Aetheryte> snap4 = registry.getByChunk(WORLD_ID, 0, 0);
        assertThat(snap4).isNotSameAs(snap3).containsExactly(second);
        assertThat(snap3).containsExactly(first, second);

        registry.unregister(world, second.id());
        assertThat(registry.getByChunk(WORLD_ID, 0, 0)).isSameAs(List.of());
    }
}
