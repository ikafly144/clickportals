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

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetCooldown;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.sabafly.clickportals.aetheryte.Aetheryte;
import net.sabafly.clickportals.config.PluginConfig;
import net.sabafly.clickportals.message.Messages;
import net.sabafly.clickportals.variation.AetheryteVariation;
import net.sabafly.clickportals.variation.AetheryteVariation.HitboxSection;
import net.sabafly.clickportals.variation.AetheryteVariation.ModelSection;
import net.sabafly.clickportals.variation.VariationRegistry;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * PacketEvents-backed implementation of {@link HologramService} that spawns client-only
 * {@code BLOCK_DISPLAY}, {@code TEXT_DISPLAY}, and {@code INTERACTION} entities
 * for placed Aetherytes (#6, #40).
 */
public final class PacketEventsHologramService implements HologramService {

    private static final int DISPLAY_TRANSLATION_INDEX = 11;
    private static final int DISPLAY_SCALE_INDEX = 12;
    private static final int DISPLAY_BILLBOARD_INDEX = 15;
    private static final byte BILLBOARD_CENTER = 3;
    private static final int DISPLAY_VIEW_RANGE_INDEX = 17;
    private static final double BASE_VIEW_RANGE_BLOCKS = 64.0;
    private static final int BLOCK_DISPLAY_STATE_INDEX = 23;
    private static final int TEXT_DISPLAY_TEXT_INDEX = 23;
    private static final int TEXT_DISPLAY_STYLE_FLAGS_INDEX = 27;
    private static final byte STYLE_FLAG_SHADOW = 0x01;

    private static final int INTERACTION_WIDTH_INDEX = 8;
    private static final int INTERACTION_HEIGHT_INDEX = 9;
    private static final int INTERACTION_RESPONSIVE_INDEX = 10;
    private static final long INTERACT_DEBOUNCE_MS = 150L;
    private static final ResourceLocation COOLDOWN_GROUP_RESOURCE =
            new ResourceLocation("clickportals", "aetheryte_place");

    static final int MAX_ENTITY_ID_ATTEMPTS = 64;
    static final int MAX_COLLIDED_IDS_PER_WORLD = 1024;
    static final long RECOVERY_WINDOW_MS = 10_000L;
    static final int MAX_RECOVERIES_PER_WINDOW = 5;
    static final long COLLISION_LOG_COOLDOWN_MS = 60_000L;
    private static final int AETHERYTE_LOCK_STRIPES = 64;
    private static final int FALLBACK_ID_MIN = 1_000_000_000;
    private static final int FALLBACK_ID_BOUND = 1_900_000_000;
    private static final int[] EMPTY_INT_ARRAY = new int[0];
    private static final Logger DEFAULT_LOGGER = LoggerFactory.getLogger(PacketEventsHologramService.class);

    @FunctionalInterface
    interface EntityIdAllocator {
        int nextEntityId(World world);
    }

    @FunctionalInterface
    interface PacketSender {
        boolean send(Player player, PacketWrapper<?> packet);
    }

    @FunctionalInterface
    interface DelayedPlayerTaskRunner {
        void runDelayed(Player player, Runnable task, long delayTicks);
    }

    /**
     * Bundle of client-side entity IDs and deterministic child UUIDs allocated for a single Aetheryte (#20).
     */
    record ClientEntitySet(
            UUID aetheryteId,
            UUID worldId,
            int generation,
            int bodyDisplayId,
            int textDisplayId,
            int interactionId,
            UUID bodyUuid,
            UUID textUuid,
            UUID interactionUuid
    ) {
        /**
         * Returns the three allocated entity IDs as an int array.
         */
        int[] toArray() {
            return new int[]{bodyDisplayId, textDisplayId, interactionId};
        }

        /**
         * Returns {@code true} if {@code entityId} belongs to this set and matches its deterministic child UUID.
         */
        boolean matchesChildUuid(final int entityId, final UUID uuid) {
            if (entityId == bodyDisplayId) {
                return bodyUuid.equals(uuid);
            }
            if (entityId == textDisplayId) {
                return textUuid.equals(uuid);
            }
            if (entityId == interactionId) {
                return interactionUuid.equals(uuid);
            }
            return false;
        }
    }

    private static final class PlayerVisualState {
        volatile UUID worldId;
        final Map<UUID, ClientEntitySet> spawnedByAetheryte = new ConcurrentHashMap<>();
        final Map<Integer, ClientEntitySet> spawnedByEntityId = new ConcurrentHashMap<>();
        final Map<Integer, AtomicInteger> pendingSelfDestroys = new ConcurrentHashMap<>();
        final Set<ClientEntitySet> pendingRecoveries = ConcurrentHashMap.newKeySet();
        final Set<ClientEntitySet> pendingDelayedRetries = ConcurrentHashMap.newKeySet();
        final Set<Integer> collidedEntityIds = ConcurrentHashMap.newKeySet();

        PlayerVisualState(final UUID worldId) {
            this.worldId = worldId;
        }
    }

    private static final class RecoveryRateLimiter {
        private boolean windowInitialized;
        private long windowStartMillis;
        private int recoveriesInWindow;
        private boolean warnInitialized;
        private long lastWarnMillis;

        synchronized long tryAcquireOrDelayMillis(final long nowMillis) {
            if (!windowInitialized || (nowMillis - windowStartMillis) >= RECOVERY_WINDOW_MS) {
                windowInitialized = true;
                windowStartMillis = nowMillis;
                recoveriesInWindow = 1;
                return 0L;
            }
            if (recoveriesInWindow >= MAX_RECOVERIES_PER_WINDOW) {
                return Math.max(1L, RECOVERY_WINDOW_MS - (nowMillis - windowStartMillis));
            }
            recoveriesInWindow++;
            return 0L;
        }

        synchronized boolean shouldWarn(final long nowMillis) {
            if (!warnInitialized || (nowMillis - lastWarnMillis) >= COLLISION_LOG_COOLDOWN_MS) {
                warnInitialized = true;
                lastWarnMillis = nowMillis;
                return true;
            }
            return false;
        }
    }

    private final Logger logger;
    private final EntityIdAllocator entityIdAllocator;
    private final AtomicInteger emergencyFallbackCounter = new AtomicInteger(
            ThreadLocalRandom.current().nextInt(FALLBACK_ID_MIN, FALLBACK_ID_BOUND)
    );
    private final PacketSender packetSender;
    private final Supplier<Collection<? extends Player>> onlinePlayersSupplier;
    private final BiConsumer<Player, Runnable> playerTaskRunner;
    private final DelayedPlayerTaskRunner delayedPlayerTaskRunner;
    private final LongSupplier clockMillisSupplier;
    private final BooleanSupplier packetRuntimeReady;

    // Lock hierarchy (never acquire out of order):
    // 1. lifecycleLock (writeLock in destroyAll/unloadWorld; readLock in show/hide/refresh/recover)
    // 2. aetheryteLocks stripe (per Aetheryte UUID inside readLock)
    // 3. PlayerVisualState monitor (world transition / same-world snapshot only)
    private final ReentrantReadWriteLock lifecycleLock = new ReentrantReadWriteLock();
    private final Object[] aetheryteLocks = createLockStripes();
    private volatile boolean destroyed;

    private final Map<UUID, ClientEntitySet> entitiesByAetheryte = new ConcurrentHashMap<>();
    private final Map<UUID, Aetheryte> latestAetheryteById = new ConcurrentHashMap<>();
    private final Map<UUID, Map<Integer, UUID>> aetheryteByWorldAndEntityId = new ConcurrentHashMap<>();
    private final Map<UUID, Set<Integer>> collidedIdsByWorld = new ConcurrentHashMap<>();
    private final Map<UUID, RecoveryRateLimiter> recoveryLimitersByAetheryte = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerVisualState> visualStateByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastInteractMillisByPlayer = new ConcurrentHashMap<>();
    private final Map<String, Integer> blockStateIdCache = new ConcurrentHashMap<>();

    private final VariationRegistry variationRegistry;
    private final Messages messages;
    private final Predicate<UUID> externalModelPredicate;
    private volatile float viewRangeMultiplier;
    private volatile @Nullable BiConsumer<Player, UUID> interactionHandler;
    private @Nullable PacketListenerCommon registeredInteractListener;
    private @Nullable PacketListenerCommon registeredCollisionMonitorListener;

    /**
     * Creates a new {@link PacketEventsHologramService} with default variations and messages.
     */
    public PacketEventsHologramService(final double viewDistanceBlocks) {
        this(viewDistanceBlocks, VariationRegistry.defaults(), Messages.defaults(), id -> false);
    }

    /**
     * Creates a new {@link PacketEventsHologramService} with the given view distance, {@link VariationRegistry},
     * and {@link Messages} service.
     */
    public PacketEventsHologramService(
            final double viewDistanceBlocks,
            final VariationRegistry variationRegistry,
            final Messages messages
    ) {
        this(viewDistanceBlocks, variationRegistry, messages, id -> false);
    }

    /**
     * Creates a new {@link PacketEventsHologramService} with external model predicate (#46).
     */
    public PacketEventsHologramService(
            final double viewDistanceBlocks,
            final VariationRegistry variationRegistry,
            final Messages messages,
            final Predicate<UUID> externalModelPredicate
    ) {
        this(
                viewDistanceBlocks,
                variationRegistry,
                messages,
                externalModelPredicate,
                DEFAULT_LOGGER,
                createDefaultEntityIdAllocator(),
                PacketEventsHologramService::sendLivePacket,
                PacketEventsHologramService::getLiveOnlinePlayers,
                createPlayerTaskRunner(null),
                createDelayedPlayerTaskRunner(null),
                System::currentTimeMillis,
                PacketEventsHologramService::isLivePacketRuntimeReady,
                true
        );
    }

    /**
     * Creates a new {@link PacketEventsHologramService} bound to a {@link Plugin} for Folia-safe recovery scheduling
     * and plugin logging.
     */
    public PacketEventsHologramService(
            final Plugin plugin,
            final double viewDistanceBlocks,
            final VariationRegistry variationRegistry,
            final Messages messages,
            final Predicate<UUID> externalModelPredicate
    ) {
        this(
                viewDistanceBlocks,
                variationRegistry,
                messages,
                externalModelPredicate,
                plugin.getSLF4JLogger(),
                createDefaultEntityIdAllocator(),
                PacketEventsHologramService::sendLivePacket,
                PacketEventsHologramService::getLiveOnlinePlayers,
                createPlayerTaskRunner(plugin),
                createDelayedPlayerTaskRunner(plugin),
                System::currentTimeMillis,
                PacketEventsHologramService::isLivePacketRuntimeReady,
                true
        );
    }

    /**
     * Package-private constructor for unit tests injecting allocator, packet sender, player supplier, task runners, and clock.
     */
    PacketEventsHologramService(
            final double viewDistanceBlocks,
            final VariationRegistry variationRegistry,
            final Messages messages,
            final Predicate<UUID> externalModelPredicate,
            final Logger logger,
            final EntityIdAllocator entityIdAllocator,
            final PacketSender packetSender,
            final Supplier<Collection<? extends Player>> onlinePlayersSupplier,
            final BiConsumer<Player, Runnable> playerTaskRunner,
            final DelayedPlayerTaskRunner delayedPlayerTaskRunner,
            final LongSupplier clockMillisSupplier,
            final BooleanSupplier packetRuntimeReady,
            final boolean registerPacketListeners
    ) {
        this.variationRegistry = variationRegistry;
        this.messages = messages;
        this.externalModelPredicate = externalModelPredicate;
        this.logger = logger;
        this.entityIdAllocator = entityIdAllocator;
        this.packetSender = packetSender;
        this.onlinePlayersSupplier = onlinePlayersSupplier;
        this.playerTaskRunner = playerTaskRunner;
        this.delayedPlayerTaskRunner = delayedPlayerTaskRunner;
        this.clockMillisSupplier = clockMillisSupplier;
        this.packetRuntimeReady = packetRuntimeReady;
        this.viewRangeMultiplier = (float) Math.max(0.05, viewDistanceBlocks / BASE_VIEW_RANGE_BLOCKS);
        if (registerPacketListeners) {
            registerPacketListenersIfReady();
        }
    }

    private static Object[] createLockStripes() {
        final Object[] stripes = new Object[AETHERYTE_LOCK_STRIPES];
        for (int i = 0; i < stripes.length; i++) {
            stripes[i] = new Object();
        }
        return stripes;
    }

    private Object lockFor(final UUID aetheryteId) {
        return aetheryteLocks[(aetheryteId.hashCode() & Integer.MAX_VALUE) % aetheryteLocks.length];
    }

    static EntityIdAllocator createDefaultEntityIdAllocator() {
        final AtomicInteger fallbackCounter = new AtomicInteger(
                ThreadLocalRandom.current().nextInt(FALLBACK_ID_MIN, FALLBACK_ID_BOUND)
        );
        return world -> {
            final int serverId = tryAllocateServerEntityId(world);
            if (serverId > 0) {
                return serverId;
            }
            return nextFallbackEntityId(fallbackCounter);
        };
    }

    @SuppressWarnings("deprecation")
    private static int tryAllocateServerEntityId(final World world) {
        try {
            if (Bukkit.getServer() == null) {
                return -1;
            }
            return Bukkit.getUnsafe().nextEntityId(world);
        } catch (final Throwable ignored) {
            return -1;
        }
    }

    static int nextFallbackEntityId(final AtomicInteger counter) {
        return counter.getAndUpdate(v -> (v <= 0 || v == Integer.MAX_VALUE) ? FALLBACK_ID_MIN : v + 1);
    }

    private static boolean sendLivePacket(final Player player, final PacketWrapper<?> packet) {
        final PacketEventsAPI<?> api = PacketEvents.getAPI();
        if (api == null || !api.isInitialized()) {
            return false;
        }
        if (api.getPlayerManager().getChannel(player) == null) {
            return false;
        }
        api.getPlayerManager().sendPacket(player, packet);
        return true;
    }

    private static boolean isLivePacketRuntimeReady() {
        final PacketEventsAPI<?> api = PacketEvents.getAPI();
        return api != null && api.isInitialized();
    }

    private static Collection<? extends Player> getLiveOnlinePlayers() {
        return Bukkit.getServer() == null ? List.of() : Bukkit.getOnlinePlayers();
    }

    private static BiConsumer<Player, Runnable> createPlayerTaskRunner(final @Nullable Plugin plugin) {
        if (plugin == null) {
            return (player, task) -> task.run();
        }
        return (player, task) -> {
            if (!plugin.isEnabled()) {
                return;
            }
            try {
                player.getScheduler().run(plugin, scheduled -> task.run(), null);
            } catch (final Throwable ignored) {
                if (Bukkit.getServer() == null) {
                    task.run();
                }
            }
        };
    }

    private static DelayedPlayerTaskRunner createDelayedPlayerTaskRunner(final @Nullable Plugin plugin) {
        if (plugin == null) {
            return (player, task, delayTicks) -> {};
        }
        return (player, task, delayTicks) -> {
            if (!plugin.isEnabled()) {
                return;
            }
            try {
                player.getScheduler().runDelayed(plugin, scheduled -> task.run(), null, Math.max(1L, delayTicks));
            } catch (final Throwable ignored) {
                // Scheduler unavailable during shutdown/test
            }
        };
    }

    @Override
    public void updateSettings(final PluginConfig config) {
        this.viewRangeMultiplier = (float) Math.max(0.05, config.hologramViewDistance() / BASE_VIEW_RANGE_BLOCKS);
        this.blockStateIdCache.clear();
    }

    /**
     * Registers PacketEvents listeners for {@code INTERACT_ENTITY} handling and outgoing entity ID collision monitoring.
     */
    private void registerPacketListenersIfReady() {
        final PacketEventsAPI<?> api = PacketEvents.getAPI();
        if (api == null || api.getEventManager() == null) {
            return;
        }
        final PacketListenerAbstract interactListener = new PacketListenerAbstract(PacketListenerPriority.NORMAL) {
            @Override
            public void onPacketReceive(final PacketReceiveEvent event) {
                if (event.getPacketType() != PacketType.Play.Client.INTERACT_ENTITY) {
                    return;
                }
                final User user = event.getUser();
                final UUID userId = user != null ? user.getUUID() : null;
                if (userId == null) {
                    return;
                }
                final WrapperPlayClientInteractEntity wrapper = new WrapperPlayClientInteractEntity(event);
                if (handleIncomingInteract(
                        userId,
                        event.getPlayer() instanceof Player player ? player : null,
                        wrapper.getEntityId(),
                        wrapper.getAction(),
                        wrapper.getHand()
                )) {
                    event.setCancelled(true);
                }
            }

            @Override
            public void onUserDisconnect(final UserDisconnectEvent event) {
                final User user = event.getUser();
                if (user != null && user.getUUID() != null) {
                    handleUserDisconnect(user.getUUID());
                }
            }
        };
        final PacketListenerAbstract monitorListener = new PacketListenerAbstract(PacketListenerPriority.MONITOR) {
            @Override
            public void onPacketSend(final PacketSendEvent event) {
                handleOutgoingPacketSend(event);
            }
        };
        api.getEventManager().registerListener(interactListener);
        api.getEventManager().registerListener(monitorListener);
        this.registeredInteractListener = interactListener;
        this.registeredCollisionMonitorListener = monitorListener;
    }

    boolean handleIncomingInteract(
            final UUID userId,
            final @Nullable Player eventPlayer,
            final int entityId,
            final WrapperPlayClientInteractEntity.InteractAction action,
            final InteractionHand hand
    ) {
        final PlayerVisualState state = visualStateByPlayer.get(userId);
        final ClientEntitySet targetSet = state != null ? state.spawnedByEntityId.get(entityId) : null;
        if (targetSet == null) {
            return false;
        }
        final BiConsumer<Player, UUID> handler = interactionHandler;
        if (handler == null) {
            return true;
        }
        // In Minecraft 26.1+, ServerboundInteractPacket always decodes as INTERACT_AT in PacketEvents
        if ((action == WrapperPlayClientInteractEntity.InteractAction.INTERACT
                || action == WrapperPlayClientInteractEntity.InteractAction.INTERACT_AT)
                && hand == InteractionHand.MAIN_HAND) {
            final Player player = resolvePlayer(userId, eventPlayer);
            if (player != null && shouldTriggerInteraction(userId)) {
                handler.accept(player, targetSet.aetheryteId());
            }
        }
        return true;
    }

    void handleUserDisconnect(final UUID userId) {
        lastInteractMillisByPlayer.remove(userId);
        visualStateByPlayer.remove(userId);
    }

    void handleOutgoingPacketSend(final PacketSendEvent event) {
        final var packetType = event.getPacketType();
        if (packetType != PacketType.Play.Server.SPAWN_ENTITY
                && packetType != PacketType.Play.Server.DESTROY_ENTITIES) {
            return;
        }
        final User user = event.getUser();
        final UUID userId = user != null ? user.getUUID() : null;
        if (userId == null) {
            return;
        }
        final PlayerVisualState state = visualStateByPlayer.get(userId);
        if (state == null || (state.spawnedByEntityId.isEmpty() && state.pendingSelfDestroys.isEmpty())) {
            return;
        }
        final @Nullable Player eventPlayer = event.getPlayer() instanceof Player player ? player : null;
        if (packetType == PacketType.Play.Server.SPAWN_ENTITY) {
            if (event.isCancelled() || state.spawnedByEntityId.isEmpty()) {
                return;
            }
            handleOutgoingSpawnPacketSend(event, userId, eventPlayer, state);
        } else {
            final boolean cancelled = event.isCancelled();
            if (cancelled && state.pendingSelfDestroys.isEmpty()) {
                return;
            }
            handleOutgoingDestroyPacketSend(event, userId, eventPlayer, state, cancelled);
        }
    }

    private void handleOutgoingSpawnPacketSend(
            final PacketSendEvent event,
            final UUID userId,
            final @Nullable Player eventPlayer,
            final PlayerVisualState state
    ) {
        final PacketWrapper<?> lastUsedWrapper = event.getLastUsedWrapper();
        if (lastUsedWrapper instanceof WrapperPlayServerSpawnEntity wrapper) {
            handleOutgoingSpawnEntity(
                    userId,
                    eventPlayer,
                    wrapper.getEntityId(),
                    wrapper.getUUID(),
                    false
            );
            return;
        }
        final @Nullable Object buf = event.getByteBuf();
        if (buf == null || !ByteBufHelper.isReadable(buf)) {
            return;
        }
        final int entityId;
        final Optional<UUID> packetUuid;
        final int readerIndex = ByteBufHelper.readerIndex(buf);
        try {
            entityId = ByteBufHelper.readVarInt(buf);
            if (state.spawnedByEntityId.get(entityId) == null) {
                return;
            }
            final ServerVersion serverVersion = event.getServerVersion();
            if (serverVersion != null && serverVersion.isOlderThan(ServerVersion.V_1_9)) {
                packetUuid = Optional.empty();
            } else {
                if (ByteBufHelper.readableBytes(buf) < Long.BYTES * 2) {
                    return;
                }
                final long mostSigBits = ByteBufHelper.readLong(buf);
                final long leastSigBits = ByteBufHelper.readLong(buf);
                packetUuid = Optional.of(new UUID(mostSigBits, leastSigBits));
            }
        } catch (final RuntimeException ignored) {
            return;
        } finally {
            ByteBufHelper.readerIndex(buf, readerIndex);
        }
        handleOutgoingSpawnEntity(userId, eventPlayer, entityId, packetUuid, false);
    }

    private void handleOutgoingDestroyPacketSend(
            final PacketSendEvent event,
            final UUID userId,
            final @Nullable Player eventPlayer,
            final PlayerVisualState state,
            final boolean cancelled
    ) {
        final PacketWrapper<?> lastUsedWrapper = event.getLastUsedWrapper();
        if (lastUsedWrapper instanceof WrapperPlayServerDestroyEntities wrapper) {
            handleOutgoingDestroyEntities(userId, eventPlayer, wrapper.getEntityIds(), cancelled);
            return;
        }
        final ServerVersion serverVersion = event.getServerVersion();
        if (serverVersion != null && serverVersion.isOlderThan(ServerVersion.V_1_18)) {
            final WrapperPlayServerDestroyEntities wrapper = new WrapperPlayServerDestroyEntities(event);
            handleOutgoingDestroyEntities(userId, eventPlayer, wrapper.getEntityIds(), cancelled);
            return;
        }
        final @Nullable Object buf = event.getByteBuf();
        if (buf == null || !ByteBufHelper.isReadable(buf)) {
            return;
        }
        @Nullable Map<ClientEntitySet, Integer> affectedSets = null;
        final int readerIndex = ByteBufHelper.readerIndex(buf);
        try {
            final int count = ByteBufHelper.readVarInt(buf);
            if (count <= 0) {
                return;
            }
            for (int i = 0; i < count; i++) {
                if (!ByteBufHelper.isReadable(buf)) {
                    break;
                }
                final int id = ByteBufHelper.readVarInt(buf);
                affectedSets = processDestroyedEntityId(state, id, cancelled, affectedSets);
                if (cancelled && state.pendingSelfDestroys.isEmpty()) {
                    break;
                }
            }
        } catch (final RuntimeException ignored) {
            // Truncated or malformed buffer; stop reading while keeping already-processed entries consistent
        } finally {
            ByteBufHelper.readerIndex(buf, readerIndex);
        }
        scheduleDestroyCollisionRecoveries(userId, eventPlayer, state, affectedSets);
    }

    void handleOutgoingSpawnEntity(
            final UUID userId,
            final @Nullable Player eventPlayer,
            final int entityId,
            final Optional<UUID> packetUuid,
            final boolean cancelled
    ) {
        if (cancelled) {
            return;
        }
        final PlayerVisualState state = visualStateByPlayer.get(userId);
        if (state == null) {
            return;
        }
        final ClientEntitySet set = state.spawnedByEntityId.get(entityId);
        if (set == null) {
            return;
        }
        if (packetUuid.isPresent() && set.matchesChildUuid(entityId, packetUuid.get())) {
            return;
        }
        if (!state.spawnedByEntityId.remove(entityId, set)) {
            return;
        }
        removeWorldEntityMapping(set.worldId(), entityId, set.aetheryteId());
        recordCollidedId(set.worldId(), entityId);
        recordPlayerCollidedId(state, entityId);
        scheduleCollisionRecovery(userId, eventPlayer, state, set, entityId, "SPAWN_ENTITY");
    }

    void handleOutgoingDestroyEntities(
            final UUID userId,
            final @Nullable Player eventPlayer,
            final int @Nullable [] entityIds,
            final boolean cancelled
    ) {
        if (entityIds == null || entityIds.length == 0) {
            return;
        }
        final PlayerVisualState state = visualStateByPlayer.get(userId);
        if (state == null) {
            return;
        }
        @Nullable Map<ClientEntitySet, Integer> affectedSets = null;
        for (final int id : entityIds) {
            affectedSets = processDestroyedEntityId(state, id, cancelled, affectedSets);
        }
        scheduleDestroyCollisionRecoveries(userId, eventPlayer, state, affectedSets);
    }

    private @Nullable Map<ClientEntitySet, Integer> processDestroyedEntityId(
            final PlayerVisualState state,
            final int id,
            final boolean cancelled,
            @Nullable Map<ClientEntitySet, Integer> affectedSets
    ) {
        if (consumeSelfDestroy(state, id)) {
            return affectedSets;
        }
        if (cancelled) {
            return affectedSets;
        }
        final ClientEntitySet set = state.spawnedByEntityId.get(id);
        if (set != null && state.spawnedByEntityId.remove(id, set)) {
            removeWorldEntityMapping(set.worldId(), id, set.aetheryteId());
            recordCollidedId(set.worldId(), id);
            recordPlayerCollidedId(state, id);
            if (affectedSets == null) {
                affectedSets = new HashMap<>(4);
            }
            affectedSets.putIfAbsent(set, id);
        }
        return affectedSets;
    }

    private void scheduleDestroyCollisionRecoveries(
            final UUID userId,
            final @Nullable Player eventPlayer,
            final PlayerVisualState state,
            final @Nullable Map<ClientEntitySet, Integer> affectedSets
    ) {
        if (affectedSets == null) {
            return;
        }
        for (final Map.Entry<ClientEntitySet, Integer> entry : affectedSets.entrySet()) {
            scheduleCollisionRecovery(
                    userId,
                    eventPlayer,
                    state,
                    entry.getKey(),
                    entry.getValue(),
                    "DESTROY_ENTITIES"
            );
        }
    }

    private void scheduleCollisionRecovery(
            final UUID userId,
            final @Nullable Player eventPlayer,
            final PlayerVisualState state,
            final ClientEntitySet oldSet,
            final int collidingEntityId,
            final String packetKind
    ) {
        if (destroyed || !state.pendingRecoveries.add(oldSet)) {
            return;
        }
        final Player targetPlayer = resolvePlayer(userId, eventPlayer);
        if (targetPlayer == null) {
            state.pendingRecoveries.remove(oldSet);
            return;
        }
        try {
            playerTaskRunner.accept(
                    targetPlayer,
                    () -> recoverCollision(userId, targetPlayer, state, oldSet, collidingEntityId, packetKind)
            );
        } catch (final Throwable t) {
            state.pendingRecoveries.remove(oldSet);
        }
    }

    private void scheduleDelayedCollisionRecovery(
            final UUID userId,
            final Player targetPlayer,
            final PlayerVisualState state,
            final ClientEntitySet oldSet,
            final int collidingEntityId,
            final String packetKind,
            final long delayTicks
    ) {
        if (destroyed || !state.pendingDelayedRetries.add(oldSet)) {
            return;
        }
        try {
            delayedPlayerTaskRunner.runDelayed(
                    targetPlayer,
                    () -> {
                        state.pendingDelayedRetries.remove(oldSet);
                        recoverCollision(userId, targetPlayer, state, oldSet, collidingEntityId, packetKind);
                    },
                    delayTicks
            );
        } catch (final Throwable t) {
            state.pendingDelayedRetries.remove(oldSet);
        }
    }

    private void recoverCollision(
            final UUID userId,
            final Player targetPlayer,
            final PlayerVisualState state,
            final ClientEntitySet oldSet,
            final int collidingEntityId,
            final String packetKind
    ) {
        state.pendingRecoveries.remove(oldSet);
        long retryDelayTicks = 0L;
        lifecycleLock.readLock().lock();
        try {
            if (destroyed || !targetPlayer.isOnline()) {
                return;
            }
            final World world = targetPlayer.getWorld();
            if (world == null || !world.getUID().equals(oldSet.worldId())) {
                return;
            }
            synchronized (lockFor(oldSet.aetheryteId())) {
                if (destroyed || visualStateByPlayer.get(userId) != state) {
                    return;
                }
                if (!oldSet.equals(state.spawnedByAetheryte.get(oldSet.aetheryteId()))) {
                    return;
                }
                final Aetheryte latest = latestAetheryteById.get(oldSet.aetheryteId());
                if (latest == null || !latest.worldId().equals(oldSet.worldId())) {
                    return;
                }
                final ClientEntitySet current = entitiesByAetheryte.get(oldSet.aetheryteId());
                if (current == null) {
                    return;
                }

                final RecoveryRateLimiter limiter = recoveryLimitersByAetheryte.computeIfAbsent(
                        oldSet.aetheryteId(),
                        ignored -> new RecoveryRateLimiter()
                );
                final long now = clockMillisSupplier.getAsLong();
                final ClientEntitySet newSet;
                final boolean reallocated;
                if (current.equals(oldSet)) {
                    final long delayMillis = limiter.tryAcquireOrDelayMillis(now);
                    if (delayMillis > 0L) {
                        retryDelayTicks = Math.max(1L, (delayMillis + 49L) / 50L) + 1L;
                        if (limiter.shouldWarn(now)) {
                            logger.warn(
                                    "Entity ID collision recovery rate-limited for Aetheryte '{}' ({}) in world {} on {} (entityId={}); scheduling delayed retry in {} ticks.",
                                    latest.name(),
                                    latest.id(),
                                    world.getName(),
                                    packetKind,
                                    collidingEntityId,
                                    retryDelayTicks
                            );
                        }
                        newSet = null;
                        reallocated = false;
                    } else {
                        final ClientEntitySet replacement = allocateEntitySet(
                                oldSet.aetheryteId(),
                                world,
                                oldSet.generation() + 1
                        );
                        entitiesByAetheryte.put(oldSet.aetheryteId(), replacement);
                        unregisterWorldEntityMapping(oldSet);
                        registerWorldEntityMapping(replacement);
                        newSet = replacement;
                        reallocated = true;
                    }
                } else {
                    newSet = current;
                    reallocated = false;
                }

                if (newSet != null) {
                    final int[] survivingSiblingIds = detachOwnedEntityIds(state, oldSet);
                    state.spawnedByAetheryte.remove(oldSet.aetheryteId(), oldSet);
                    state.pendingDelayedRetries.remove(oldSet);
                    sendDestroyPacket(targetPlayer, state, survivingSiblingIds);
                    sendSpawnPacketsLocked(targetPlayer, latest, state, newSet);

                    if (reallocated && limiter.shouldWarn(now)) {
                        logger.warn(
                                "Detected PacketEvents entity ID collision for Aetheryte '{}' ({}) in world {} via {} (colliding entityId={}); reallocated new interaction entityId={}.",
                                latest.name(),
                                latest.id(),
                                world.getName(),
                                packetKind,
                                collidingEntityId,
                                newSet.interactionId()
                        );
                    }
                }
            }
        } finally {
            lifecycleLock.readLock().unlock();
        }
        if (retryDelayTicks > 0L) {
            scheduleDelayedCollisionRecovery(
                    userId,
                    targetPlayer,
                    state,
                    oldSet,
                    collidingEntityId,
                    packetKind,
                    retryDelayTicks
            );
        }
    }

    private static @Nullable Player resolvePlayer(final UUID userId, final @Nullable Player eventPlayer) {
        if (eventPlayer != null) {
            return eventPlayer;
        }
        return Bukkit.getServer() != null ? Bukkit.getPlayer(userId) : null;
    }

    /**
     * Debounces duplicate {@code INTERACT_AT} + {@code INTERACT} packet pairs from a single right-click.
     */
    private boolean shouldTriggerInteraction(final UUID playerId) {
        final long now = clockMillisSupplier.getAsLong();
        final boolean[] allowed = {false};
        lastInteractMillisByPlayer.compute(playerId, (id, previous) -> {
            if (previous == null || (now - previous) >= INTERACT_DEBOUNCE_MS) {
                allowed[0] = true;
                return now;
            }
            return previous;
        });
        return allowed[0];
    }

    /**
     * Returns or allocates the bundle of client-side entity IDs for the given Aetheryte in its world.
     * Caller must hold {@link #lockFor(UUID)} for {@code aetheryte.id()}.
     */
    private ClientEntitySet getOrCreateEntitySet(final Aetheryte aetheryte, final World world) {
        final UUID worldId = world.getUID();
        final ClientEntitySet existing = entitiesByAetheryte.get(aetheryte.id());
        if (existing != null && existing.worldId().equals(worldId)) {
            return existing;
        }
        if (existing != null) {
            unregisterWorldEntityMapping(existing);
        }
        final int nextGeneration = existing == null ? 0 : existing.generation() + 1;
        final ClientEntitySet created = allocateEntitySet(aetheryte.id(), world, nextGeneration);
        entitiesByAetheryte.put(aetheryte.id(), created);
        registerWorldEntityMapping(created);
        return created;
    }

    private ClientEntitySet allocateEntitySet(final UUID aetheryteId, final World world, final int generation) {
        final UUID worldId = world.getUID();
        final Set<Integer> localTaken = new HashSet<>(6);
        final int bodyId = allocateDistinctEntityId(world, worldId, localTaken);
        final int textId = allocateDistinctEntityId(world, worldId, localTaken);
        final int interactionId = allocateDistinctEntityId(world, worldId, localTaken);
        return new ClientEntitySet(
                aetheryteId,
                worldId,
                generation,
                bodyId,
                textId,
                interactionId,
                deriveChildUuid(aetheryteId, "body", generation),
                deriveChildUuid(aetheryteId, "text", generation),
                deriveChildUuid(aetheryteId, "interaction", generation)
        );
    }

    private int allocateDistinctEntityId(final World world, final UUID worldId, final Set<Integer> localTaken) {
        final Map<Integer, UUID> worldIds = aetheryteByWorldAndEntityId.get(worldId);
        final Set<Integer> collided = collidedIdsByWorld.get(worldId);
        for (int attempt = 0; attempt < MAX_ENTITY_ID_ATTEMPTS; attempt++) {
            final int candidate = entityIdAllocator.nextEntityId(world);
            if (candidate <= 0 || localTaken.contains(candidate)) {
                continue;
            }
            if (worldIds != null && worldIds.containsKey(candidate)) {
                continue;
            }
            if (collided != null && collided.contains(candidate)) {
                continue;
            }
            localTaken.add(candidate);
            return candidate;
        }
        for (int attempt = 0; attempt < MAX_ENTITY_ID_ATTEMPTS; attempt++) {
            final int candidate = nextFallbackEntityId(emergencyFallbackCounter);
            if (!localTaken.contains(candidate) && (worldIds == null || !worldIds.containsKey(candidate))) {
                localTaken.add(candidate);
                return candidate;
            }
        }
        final int candidate = nextFallbackEntityId(emergencyFallbackCounter);
        localTaken.add(candidate);
        return candidate;
    }

    private void registerWorldEntityMapping(final ClientEntitySet set) {
        final Map<Integer, UUID> worldMap = aetheryteByWorldAndEntityId.computeIfAbsent(
                set.worldId(),
                ignored -> new ConcurrentHashMap<>()
        );
        worldMap.put(set.bodyDisplayId(), set.aetheryteId());
        worldMap.put(set.textDisplayId(), set.aetheryteId());
        worldMap.put(set.interactionId(), set.aetheryteId());
    }

    private void unregisterWorldEntityMapping(final ClientEntitySet set) {
        final Map<Integer, UUID> worldMap = aetheryteByWorldAndEntityId.get(set.worldId());
        if (worldMap == null) {
            return;
        }
        worldMap.remove(set.bodyDisplayId(), set.aetheryteId());
        worldMap.remove(set.textDisplayId(), set.aetheryteId());
        worldMap.remove(set.interactionId(), set.aetheryteId());
    }

    private void removeWorldEntityMapping(final UUID worldId, final int entityId, final UUID aetheryteId) {
        final Map<Integer, UUID> worldMap = aetheryteByWorldAndEntityId.get(worldId);
        if (worldMap != null) {
            worldMap.remove(entityId, aetheryteId);
        }
    }

    private void recordCollidedId(final UUID worldId, final int entityId) {
        final Set<Integer> collided = collidedIdsByWorld.computeIfAbsent(
                worldId,
                ignored -> ConcurrentHashMap.newKeySet()
        );
        if (collided.size() >= MAX_COLLIDED_IDS_PER_WORLD) {
            collided.clear();
        }
        collided.add(entityId);
    }

    private static void recordPlayerCollidedId(final PlayerVisualState state, final int entityId) {
        if (state.collidedEntityIds.size() >= MAX_COLLIDED_IDS_PER_WORLD) {
            state.collidedEntityIds.clear();
        }
        state.collidedEntityIds.add(entityId);
    }

    @Override
    public Optional<UUID> resolveInteractionTarget(final int entityId) {
        for (final Map<Integer, UUID> worldMap : aetheryteByWorldAndEntityId.values()) {
            final UUID match = worldMap.get(entityId);
            if (match != null) {
                return Optional.of(match);
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<UUID> resolveInteractionTarget(final UUID worldId, final int entityId) {
        final Map<Integer, UUID> worldMap = aetheryteByWorldAndEntityId.get(worldId);
        if (worldMap == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(worldMap.get(entityId));
    }

    @Override
    public void setInteractionHandler(final BiConsumer<Player, UUID> handler) {
        this.interactionHandler = handler;
    }

    @Override
    public void removePlayer(final UUID playerId) {
        handleUserDisconnect(playerId);
    }

    @Override
    public void showAetheryte(final Aetheryte aetheryte) {
        if (destroyed || !packetRuntimeReady.getAsBoolean()) {
            return;
        }
        lifecycleLock.readLock().lock();
        try {
            if (destroyed) {
                return;
            }
            synchronized (lockFor(aetheryte.id())) {
                latestAetheryteById.put(aetheryte.id(), aetheryte);
            }
        } finally {
            lifecycleLock.readLock().unlock();
        }
        for (final Player player : onlinePlayersSupplier.get()) {
            if (destroyed) {
                return;
            }
            final World world = player.getWorld();
            if (world != null && world.getUID().equals(aetheryte.worldId())) {
                sendSpawnPackets(player, aetheryte);
            }
        }
    }

    @Override
    public void hideAetheryte(final UUID aetheryteId) {
        lifecycleLock.readLock().lock();
        try {
            synchronized (lockFor(aetheryteId)) {
                final ClientEntitySet set = entitiesByAetheryte.remove(aetheryteId);
                latestAetheryteById.remove(aetheryteId);
                recoveryLimitersByAetheryte.remove(aetheryteId);
                if (set != null) {
                    unregisterWorldEntityMapping(set);
                }

                final boolean runtimeReady = !destroyed && packetRuntimeReady.getAsBoolean();
                for (final Player player : onlinePlayersSupplier.get()) {
                    final UUID playerId = player.getUniqueId();
                    if (playerId == null) {
                        continue;
                    }
                    final PlayerVisualState state = visualStateByPlayer.get(playerId);
                    if (state == null) {
                        continue;
                    }
                    final ClientEntitySet playerSet = state.spawnedByAetheryte.remove(aetheryteId);
                    if (playerSet == null) {
                        continue;
                    }
                    state.pendingRecoveries.remove(playerSet);
                    state.pendingDelayedRetries.remove(playerSet);
                    final int[] ownedIds = detachOwnedEntityIds(state, playerSet);
                    final World world = player.getWorld();
                    if (runtimeReady && world != null && world.getUID().equals(playerSet.worldId())) {
                        sendDestroyPacket(player, state, ownedIds);
                    }
                }

                for (final PlayerVisualState state : visualStateByPlayer.values()) {
                    final ClientEntitySet staleSet = state.spawnedByAetheryte.remove(aetheryteId);
                    if (staleSet != null) {
                        state.pendingRecoveries.remove(staleSet);
                        state.pendingDelayedRetries.remove(staleSet);
                        detachOwnedEntityIds(state, staleSet);
                    }
                }
            }
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    @Override
    public void refreshPlayer(final Player player, final Collection<Aetheryte> worldAetherytes) {
        if (destroyed || !packetRuntimeReady.getAsBoolean()) {
            return;
        }
        final UUID playerId = player.getUniqueId();
        final World world = player.getWorld();
        if (playerId == null || world == null) {
            return;
        }
        final UUID currentWorldId = world.getUID();
        lifecycleLock.readLock().lock();
        try {
            if (destroyed) {
                return;
            }
            final PlayerVisualState state = visualStateByPlayer.get(playerId);
            if (state != null) {
                final int[] sameWorldOwnedIds;
                synchronized (state) {
                    if (currentWorldId.equals(state.worldId)) {
                        sameWorldOwnedIds = toIntArray(state.spawnedByEntityId.keySet());
                        state.spawnedByAetheryte.clear();
                        state.spawnedByEntityId.clear();
                    } else {
                        // Client RESPAWN already cleared entities from the previous dimension;
                        // never send old-world entity IDs in the new dimension.
                        sameWorldOwnedIds = EMPTY_INT_ARRAY;
                        state.spawnedByAetheryte.clear();
                        state.spawnedByEntityId.clear();
                        state.pendingSelfDestroys.clear();
                        state.pendingRecoveries.clear();
                        state.pendingDelayedRetries.clear();
                        state.collidedEntityIds.clear();
                        state.worldId = currentWorldId;
                    }
                }
                sendDestroyPacket(player, state, sameWorldOwnedIds);
            }
        } finally {
            lifecycleLock.readLock().unlock();
        }
        for (final Aetheryte aetheryte : worldAetherytes) {
            if (destroyed) {
                return;
            }
            if (currentWorldId.equals(aetheryte.worldId())) {
                sendSpawnPackets(player, aetheryte);
            }
        }
    }

    @Override
    public void showAetheryteToPlayer(final Player player, final Aetheryte aetheryte) {
        if (destroyed || !packetRuntimeReady.getAsBoolean()) {
            return;
        }
        final World world = player.getWorld();
        if (world != null && world.getUID().equals(aetheryte.worldId())) {
            sendSpawnPackets(player, aetheryte);
        }
    }

    @Override
    public void hideAetheryteFromPlayer(final Player player, final Aetheryte aetheryte) {
        final UUID playerId = player.getUniqueId();
        if (playerId == null) {
            return;
        }
        lifecycleLock.readLock().lock();
        try {
            synchronized (lockFor(aetheryte.id())) {
                final PlayerVisualState state = visualStateByPlayer.get(playerId);
                if (state == null || !aetheryte.worldId().equals(state.worldId)) {
                    return;
                }
                final ClientEntitySet playerSet = state.spawnedByAetheryte.remove(aetheryte.id());
                if (playerSet == null) {
                    return;
                }
                state.pendingRecoveries.remove(playerSet);
                state.pendingDelayedRetries.remove(playerSet);
                final int[] ownedIds = detachOwnedEntityIds(state, playerSet);
                if (!destroyed && packetRuntimeReady.getAsBoolean()) {
                    sendDestroyPacket(player, state, ownedIds);
                }
            }
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    @Override
    public void unloadWorld(final UUID worldId) {
        lifecycleLock.writeLock().lock();
        try {
            final List<UUID> removedAetherytes = new ArrayList<>();
            entitiesByAetheryte.entrySet().removeIf(entry -> {
                if (entry.getValue().worldId().equals(worldId)) {
                    removedAetherytes.add(entry.getKey());
                    return true;
                }
                return false;
            });
            latestAetheryteById.entrySet().removeIf(entry -> {
                if (entry.getValue().worldId().equals(worldId)) {
                    removedAetherytes.add(entry.getKey());
                    return true;
                }
                return false;
            });
            for (final UUID aetheryteId : removedAetherytes) {
                latestAetheryteById.remove(aetheryteId);
                recoveryLimitersByAetheryte.remove(aetheryteId);
            }
            aetheryteByWorldAndEntityId.remove(worldId);
            collidedIdsByWorld.remove(worldId);
            visualStateByPlayer.entrySet().removeIf(entry -> worldId.equals(entry.getValue().worldId));
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    @Override
    public void destroyAll() {
        final PacketEventsAPI<?> api = PacketEvents.getAPI();
        if (registeredInteractListener != null && api != null) {
            api.getEventManager().unregisterListener(registeredInteractListener);
            registeredInteractListener = null;
        }
        if (registeredCollisionMonitorListener != null && api != null) {
            api.getEventManager().unregisterListener(registeredCollisionMonitorListener);
            registeredCollisionMonitorListener = null;
        }
        final Map<UUID, PlayerVisualState> snapshot;
        lifecycleLock.writeLock().lock();
        try {
            destroyed = true;
            lastInteractMillisByPlayer.clear();
            blockStateIdCache.clear();
            entitiesByAetheryte.clear();
            latestAetheryteById.clear();
            aetheryteByWorldAndEntityId.clear();
            collidedIdsByWorld.clear();
            recoveryLimitersByAetheryte.clear();

            snapshot = new HashMap<>(visualStateByPlayer);
            visualStateByPlayer.clear();
        } finally {
            lifecycleLock.writeLock().unlock();
        }
        if (!packetRuntimeReady.getAsBoolean() || snapshot.isEmpty()) {
            return;
        }
        for (final Player player : onlinePlayersSupplier.get()) {
            final UUID playerId = player.getUniqueId();
            final World world = player.getWorld();
            if (playerId == null || world == null) {
                continue;
            }
            final PlayerVisualState state = snapshot.get(playerId);
            if (state == null || !world.getUID().equals(state.worldId)) {
                continue;
            }
            final int[] ownedIds = toIntArray(state.spawnedByEntityId.keySet());
            state.spawnedByAetheryte.clear();
            state.spawnedByEntityId.clear();
            state.pendingRecoveries.clear();
            state.pendingDelayedRetries.clear();
            state.collidedEntityIds.clear();
            sendDestroyPacket(player, state, ownedIds);
        }
    }

    private PlayerVisualState getOrResetPlayerState(final UUID playerId, final UUID worldId) {
        final PlayerVisualState state = visualStateByPlayer.computeIfAbsent(
                playerId,
                ignored -> new PlayerVisualState(worldId)
        );
        if (!worldId.equals(state.worldId)) {
            synchronized (state) {
                if (!worldId.equals(state.worldId)) {
                    state.spawnedByAetheryte.clear();
                    state.spawnedByEntityId.clear();
                    state.pendingSelfDestroys.clear();
                    state.pendingRecoveries.clear();
                    state.pendingDelayedRetries.clear();
                    state.collidedEntityIds.clear();
                    state.worldId = worldId;
                }
            }
        }
        return state;
    }

    private static int[] detachOwnedEntityIds(final PlayerVisualState state, final ClientEntitySet set) {
        int count = 0;
        final boolean bodyOwned = state.spawnedByEntityId.remove(set.bodyDisplayId(), set);
        if (bodyOwned) {
            count++;
        }
        final boolean textOwned = state.spawnedByEntityId.remove(set.textDisplayId(), set);
        if (textOwned) {
            count++;
        }
        final boolean interactionOwned = state.spawnedByEntityId.remove(set.interactionId(), set);
        if (interactionOwned) {
            count++;
        }
        if (count == 0) {
            return EMPTY_INT_ARRAY;
        }
        final int[] ids = new int[count];
        int idx = 0;
        if (bodyOwned) {
            ids[idx++] = set.bodyDisplayId();
        }
        if (textOwned) {
            ids[idx++] = set.textDisplayId();
        }
        if (interactionOwned) {
            ids[idx] = set.interactionId();
        }
        return ids;
    }

    private static int[] toIntArray(final Collection<Integer> ids) {
        if (ids.isEmpty()) {
            return EMPTY_INT_ARRAY;
        }
        final List<Integer> copy = new ArrayList<>(ids);
        final int[] result = new int[copy.size()];
        for (int i = 0; i < copy.size(); i++) {
            result[i] = copy.get(i);
        }
        return result;
    }

    private void sendDestroyPacket(final Player player, final PlayerVisualState state, final int[] ids) {
        if (ids.length == 0) {
            return;
        }
        for (final int id : ids) {
            state.pendingSelfDestroys.computeIfAbsent(id, ignored -> new AtomicInteger()).incrementAndGet();
        }
        boolean sent = false;
        try {
            sent = packetSender.send(player, new WrapperPlayServerDestroyEntities(ids));
        } finally {
            if (!sent) {
                for (final int id : ids) {
                    consumeSelfDestroy(state, id);
                }
            }
        }
    }

    private static boolean consumeSelfDestroy(final PlayerVisualState state, final int entityId) {
        final AtomicInteger counter = state.pendingSelfDestroys.get(entityId);
        if (counter == null) {
            return false;
        }
        while (true) {
            final int current = counter.get();
            if (current <= 0) {
                state.pendingSelfDestroys.remove(entityId, counter);
                return false;
            }
            if (counter.compareAndSet(current, current - 1)) {
                if (current == 1) {
                    state.pendingSelfDestroys.remove(entityId, counter);
                }
                return true;
            }
        }
    }

    /**
     * Parses a block state string once into its PacketEvents global block state ID, warning and falling back
     * to Lodestone if invalid.
     */
    private int resolveBlockStateGlobalId(final String stateString) {
        return blockStateIdCache.computeIfAbsent(stateString, raw -> {
            try {
                final WrappedBlockState parsed = WrappedBlockState.getByString(raw);
                if (parsed != null) {
                    return parsed.getGlobalId();
                }
            } catch (final Throwable ignored) {
                // Fall through to default Lodestone state
            }
            logger.warn("Invalid model.block '{}'; falling back to minecraft:lodestone", raw);
            try {
                return WrappedBlockState.getDefaultState(StateTypes.LODESTONE).getGlobalId();
            } catch (final Throwable ignored) {
                return 0;
            }
        });
    }

    /**
     * Sends a client-side {@code SET_COOLDOWN} packet via PacketEvents for the Aetheryte creation item cooldown
     * group (`clickportals:aetheryte_place`) (#43).
     */
    public static void sendPlacementCooldown(final Player player, final int cooldownTicks) {
        if (cooldownTicks < 0) {
            return;
        }
        try {
            final PacketEventsAPI<?> api = PacketEvents.getAPI();
            if (api == null || !api.isInitialized()) {
                return;
            }
            final WrapperPlayServerSetCooldown packet = new WrapperPlayServerSetCooldown(
                    COOLDOWN_GROUP_RESOURCE,
                    cooldownTicks
            );
            api.getPlayerManager().sendPacket(player, packet);
        } catch (final Throwable ignored) {
            // PacketEvents is not initialized in unit test environments
        }
    }

    /**
     * Derives a deterministic child UUID from a parent Aetheryte UUID, component role suffix, and recovery generation.
     */
    private static UUID deriveChildUuid(final UUID baseId, final String suffix, final int generation) {
        final String seed = generation == 0
                ? baseId.toString() + ":" + suffix
                : baseId.toString() + ":" + suffix + ":" + generation;
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Converts a 3-element double list into a PacketEvents {@link Vector3f}.
     */
    private static Vector3f toVector3f(final List<Double> values, final float fallback) {
        if (values.size() != 3) {
            return new Vector3f(fallback, fallback, fallback);
        }
        return new Vector3f(
                values.get(0).floatValue(),
                values.get(1).floatValue(),
                values.get(2).floatValue()
        );
    }

    /**
     * Sends the spawn and metadata packets for `BLOCK_DISPLAY`, `TEXT_DISPLAY`, and `INTERACTION`
     * to the given player (#40), skipping any entity IDs known to have collided for that player until recovered.
     */
    private void sendSpawnPackets(final Player player, final Aetheryte aetheryte) {
        final UUID playerId = player.getUniqueId();
        final World world = player.getWorld();
        if (destroyed || playerId == null || world == null || !world.getUID().equals(aetheryte.worldId())) {
            return;
        }
        final ClientEntitySet set;
        final PlayerVisualState state;
        final int collidedIdInSet;
        lifecycleLock.readLock().lock();
        try {
            if (destroyed) {
                return;
            }
            synchronized (lockFor(aetheryte.id())) {
                if (destroyed) {
                    return;
                }
                latestAetheryteById.put(aetheryte.id(), aetheryte);
                set = getOrCreateEntitySet(aetheryte, world);
                state = getOrResetPlayerState(playerId, world.getUID());
                collidedIdInSet = sendSpawnPacketsLocked(player, aetheryte, state, set);
            }
        } finally {
            lifecycleLock.readLock().unlock();
        }
        if (collidedIdInSet > 0 && !destroyed && !state.pendingDelayedRetries.contains(set)) {
            scheduleCollisionRecovery(playerId, player, state, set, collidedIdInSet, "REDISPLAY");
        }
    }

    /**
     * Caller must hold {@link #lifecycleLock} read lock and {@link #lockFor(UUID)} for {@code aetheryte.id()}.
     *
     * @return first collided active entity ID excluded from this re-display, or {@code -1} if none collided
     */
    private int sendSpawnPacketsLocked(
            final Player player,
            final Aetheryte aetheryte,
            final PlayerVisualState state,
            final ClientEntitySet set
    ) {
        final ClientEntitySet previousSet = state.spawnedByAetheryte.get(aetheryte.id());
        if (previousSet != null && !previousSet.equals(set)) {
            final int[] staleIds = detachOwnedEntityIds(state, previousSet);
            state.spawnedByAetheryte.remove(aetheryte.id(), previousSet);
            state.pendingRecoveries.remove(previousSet);
            state.pendingDelayedRetries.remove(previousSet);
            sendDestroyPacket(player, state, staleIds);
        } else if (previousSet != null && previousSet.equals(set) && !shouldSendBodyDisplay(aetheryte.id())) {
            if (state.spawnedByEntityId.remove(set.bodyDisplayId(), set)) {
                sendDestroyPacket(player, state, new int[]{set.bodyDisplayId()});
            }
        }

        final boolean includeBody = shouldSendBodyDisplay(aetheryte.id());
        final boolean sendBody = includeBody && !state.collidedEntityIds.contains(set.bodyDisplayId());
        final boolean sendText = !state.collidedEntityIds.contains(set.textDisplayId());
        final boolean sendInteraction = !state.collidedEntityIds.contains(set.interactionId());

        state.spawnedByAetheryte.put(aetheryte.id(), set);
        if (sendBody) {
            state.spawnedByEntityId.put(set.bodyDisplayId(), set);
        }
        if (sendText) {
            state.spawnedByEntityId.put(set.textDisplayId(), set);
        }
        if (sendInteraction) {
            state.spawnedByEntityId.put(set.interactionId(), set);
        }

        final AetheryteVariation variation = variationRegistry.getOrDefault(aetheryte.variation());
        final ModelSection model = variation.model();
        final HitboxSection hitbox = variation.hitbox();

        final Vector3f translation = toVector3f(model.translation(), 0.0f);
        final Vector3f scale = toVector3f(model.scale(), 1.0f);

        // 1. Visual Aetheryte body: BLOCK_DISPLAY
        if (sendBody) {
            final Vector3d bodyPosition = new Vector3d(aetheryte.blockX(), aetheryte.blockY(), aetheryte.blockZ());
            final int blockStateId = resolveBlockStateGlobalId(model.block());
            final List<EntityData<?>> bodyMeta = List.of(
                    new EntityData<>(DISPLAY_TRANSLATION_INDEX, EntityDataTypes.VECTOR3F, translation),
                    new EntityData<>(DISPLAY_SCALE_INDEX, EntityDataTypes.VECTOR3F, scale),
                    new EntityData<>(DISPLAY_VIEW_RANGE_INDEX, EntityDataTypes.FLOAT, viewRangeMultiplier),
                    new EntityData<>(BLOCK_DISPLAY_STATE_INDEX, EntityDataTypes.BLOCK_STATE, blockStateId)
            );

            final WrapperPlayServerSpawnEntity bodySpawn = new WrapperPlayServerSpawnEntity(
                    set.bodyDisplayId(),
                    Optional.of(set.bodyUuid()),
                    EntityTypes.BLOCK_DISPLAY,
                    bodyPosition,
                    0.0f,
                    0.0f,
                    0.0f,
                    0,
                    Optional.empty()
            );
            packetSender.send(player, bodySpawn);
            packetSender.send(player, new WrapperPlayServerEntityMetadata(set.bodyDisplayId(), bodyMeta));
        }

        // 2. TEXT_DISPLAY (floating name hologram above the Aetheryte)
        if (sendText) {
            final Vector3d textPosition = new Vector3d(
                    aetheryte.blockX() + 0.5,
                    aetheryte.blockY() + model.nameHeight(),
                    aetheryte.blockZ() + 0.5
            );
            final WrapperPlayServerSpawnEntity textSpawn = new WrapperPlayServerSpawnEntity(
                    set.textDisplayId(),
                    Optional.of(set.textUuid()),
                    EntityTypes.TEXT_DISPLAY,
                    textPosition,
                    0.0f,
                    0.0f,
                    0.0f,
                    0,
                    Optional.empty()
            );
            final Component title = messages.hologramTitle(player, aetheryte.name());
            final List<EntityData<?>> textMeta = List.of(
                    new EntityData<>(DISPLAY_BILLBOARD_INDEX, EntityDataTypes.BYTE, BILLBOARD_CENTER),
                    new EntityData<>(DISPLAY_VIEW_RANGE_INDEX, EntityDataTypes.FLOAT, viewRangeMultiplier),
                    new EntityData<>(TEXT_DISPLAY_TEXT_INDEX, EntityDataTypes.ADV_COMPONENT, title),
                    new EntityData<>(TEXT_DISPLAY_STYLE_FLAGS_INDEX, EntityDataTypes.BYTE, STYLE_FLAG_SHADOW)
            );
            packetSender.send(player, textSpawn);
            packetSender.send(player, new WrapperPlayServerEntityMetadata(set.textDisplayId(), textMeta));
        }

        // 3. INTERACTION (client-side hitbox with variation-configured width and height) (#40)
        if (sendInteraction) {
            final Vector3d interactionPosition = new Vector3d(
                    aetheryte.blockX() + 0.5,
                    aetheryte.blockY(),
                    aetheryte.blockZ() + 0.5
            );
            final WrapperPlayServerSpawnEntity interactionSpawn = new WrapperPlayServerSpawnEntity(
                    set.interactionId(),
                    Optional.of(set.interactionUuid()),
                    EntityTypes.INTERACTION,
                    interactionPosition,
                    0.0f,
                    0.0f,
                    0.0f,
                    0,
                    Optional.empty()
            );
            final float validWidth = hitbox.width() > 0.0f ? hitbox.width() : 1.0f;
            final float validHeight = hitbox.height() > 0.0f ? hitbox.height() : 1.0f;
            final List<EntityData<?>> interactionMeta = List.of(
                    new EntityData<>(INTERACTION_WIDTH_INDEX, EntityDataTypes.FLOAT, validWidth),
                    new EntityData<>(INTERACTION_HEIGHT_INDEX, EntityDataTypes.FLOAT, validHeight),
                    new EntityData<>(INTERACTION_RESPONSIVE_INDEX, EntityDataTypes.BOOLEAN, Boolean.TRUE)
            );
            packetSender.send(player, interactionSpawn);
            packetSender.send(player, new WrapperPlayServerEntityMetadata(set.interactionId(), interactionMeta));
        }

        if (includeBody && !sendBody) {
            return set.bodyDisplayId();
        }
        if (!sendText) {
            return set.textDisplayId();
        }
        if (!sendInteraction) {
            return set.interactionId();
        }
        return -1;
    }

    /**
     * Determines whether the default {@code BLOCK_DISPLAY} body entity should be spawned for the given Aetheryte (#46).
     *
     * <p>When an external model (such as BetterModel) is active, this returns {@code false} to prevent duplicate
     * rendering and Z-fighting.</p>
     *
     * @param aetheryteId the UUID of the Aetheryte
     * @return {@code true} if {@code BLOCK_DISPLAY} should be sent to clients, {@code false} if suppressed
     */
    boolean shouldSendBodyDisplay(final UUID aetheryteId) {
        return !externalModelPredicate.test(aetheryteId);
    }
}
