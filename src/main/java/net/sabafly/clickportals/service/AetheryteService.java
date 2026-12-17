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
package net.sabafly.clickportals.service;

import io.papermc.paper.entity.Leashable;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import java.util.function.UnaryOperator;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.sabafly.clickportals.aetheryte.Aetheryte;
import net.sabafly.clickportals.aetheryte.AetheryteNetwork;
import net.sabafly.clickportals.aetheryte.AetheryteRegistry;
import net.sabafly.clickportals.aetheryte.AetheryteRegistry.RegistrationOutcome;
import net.sabafly.clickportals.aetheryte.AetheryteVisibility;
import net.sabafly.clickportals.config.CastSection;
import net.sabafly.clickportals.config.PetsWarpSection;
import net.sabafly.clickportals.cost.CostBundle;
import net.sabafly.clickportals.cost.CostEntry;
import net.sabafly.clickportals.cost.CostFormatter;
import net.sabafly.clickportals.cost.CostItemQuote;
import net.sabafly.clickportals.cost.CostQuote;
import net.sabafly.clickportals.dialog.WarpDestinationQuery;
import net.sabafly.clickportals.dialog.WarpSortOrder;
import net.sabafly.clickportals.economy.EconomyProvider;
import net.sabafly.clickportals.economy.NoopEconomyProvider;
import net.sabafly.clickportals.item.AetheryteItemFactory;
import net.sabafly.clickportals.message.MessageKey;
import net.sabafly.clickportals.message.Messages;
import net.sabafly.clickportals.model.AetheryteModelService;
import net.sabafly.clickportals.model.ModelAnimationTrigger;
import net.sabafly.clickportals.model.NoopAetheryteModelService;
import net.sabafly.clickportals.permission.Permissions;
import net.sabafly.clickportals.route.DimensionRoutesConfig;
import net.sabafly.clickportals.route.DimensionWorldConfig;
import net.sabafly.clickportals.sound.SoundEventType;
import net.sabafly.clickportals.sound.SoundService;
import net.sabafly.clickportals.variation.AetheryteVariation;
import net.sabafly.clickportals.variation.AetheryteVariation.ClearanceSection;
import net.sabafly.clickportals.variation.VariationRegistry;
import net.sabafly.clickportals.visual.CastImmobilizeService;
import net.sabafly.clickportals.visual.HologramService;
import net.sabafly.clickportals.visual.NoopCastImmobilizeService;
import net.sabafly.clickportals.visual.PacketEventsHologramService;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Marker;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;

/**
 * Folia-safe application service for placing, removing, evaluating, and warping between Aetherytes
 * (#6, #11, #12, #17, #19, #36, #37, #38, #41, #42, #43).
 */
public final class AetheryteService {

    private static final int MAX_NAME_LENGTH = 32;

    /**
     * Player {@link PersistentDataContainer} key storing the server/world tick when the player last placed an Aetheryte (#43).
     */
    public static final NamespacedKey LAST_PLACE_TICK_KEY = new NamespacedKey("clickportals", "last_place_tick");

    /**
     * Player {@link PersistentDataContainer} key storing recently processed pending refund transaction IDs for idempotency (#15).
     */
    public static final NamespacedKey PROCESSED_REFUNDS_KEY = new NamespacedKey("clickportals", "processed_refunds");

    /**
     * Player {@link PersistentDataContainer} key storing favorited Aetheryte UUIDs (#56).
     */
    public static final NamespacedKey FAVORITES_KEY = new NamespacedKey("clickportals", "favorites");

    /**
     * Player {@link PersistentDataContainer} key storing the player's last selected warp sort order (#55).
     */
    public static final NamespacedKey WARP_SORT_KEY = new NamespacedKey("clickportals", "warp_sort");

    /**
     * Resolved player identity used for ownership transfers (#57).
     */
    public record ResolvedPlayer(UUID id, String name) {
    }

    private static final int MAX_TRACKED_PROCESSED_REFUNDS = 100;

    /**
     * Callback for sending client-side item cooldown packets when an Aetheryte placement cooldown is applied (#43).
     */
    @FunctionalInterface
    public interface CooldownPacketSender {
        /**
         * Sends a visual cooldown overlay packet of {@code cooldownTicks} duration to {@code player}.
         */
        void sendCooldown(Player player, int cooldownTicks);
    }

    /**
     * Result of evaluating whether a player can warp to a specific Aetheryte and at what cost (#12, #13).
     */
    public record WarpEvaluation(
            boolean allowed,
            Component costDisplay,
            @Nullable Component denyReason,
            @Nullable DenyReason denyReasonCode
    ) {
        /**
         * Category of denial for warp evaluation (#13, #26).
         */
        public enum DenyReason {
            NO_ROUTE,
            TOO_FAR,
            TOO_CLOSE,
            INSUFFICIENT_COST,
            NOT_FOUND,
            NO_PERMISSION,
            DIMENSION_DISABLED,
            VISIBILITY_DENIED,
            NETWORK_MISMATCH,
            TOO_MANY_PETS,
            OTHER
        }

        public WarpEvaluation(final boolean allowed, final Component costDisplay, final @Nullable Component denyReason) {
            this(allowed, costDisplay, denyReason, allowed ? null : DenyReason.OTHER);
        }

        /**
         * Creates an allowed evaluation with the given cost display.
         */
        public static WarpEvaluation permitted(final Component costDisplay) {
            return new WarpEvaluation(true, costDisplay, null, null);
        }

        /**
         * Creates a denied evaluation with the given cost display and rejection reason.
         */
        public static WarpEvaluation denied(final Component costDisplay, final Component denyReason) {
            return new WarpEvaluation(false, costDisplay, denyReason, DenyReason.OTHER);
        }

        /**
         * Creates a denied evaluation with the given cost display, rejection reason, and structured code.
         */
        public static WarpEvaluation denied(
                final Component costDisplay,
                final Component denyReason,
                final @Nullable DenyReason code
        ) {
            return new WarpEvaluation(false, costDisplay, denyReason, code != null ? code : DenyReason.OTHER);
        }
    }

    /**
     * Pluggable strategy for assessing and charging warp costs (#12, #13, #14).
     */
    public interface WarpCostEvaluator {
        /**
         * Evaluates the cost and affordability of warping from {@code source} (nullable) to {@code destination}.
         */
        WarpEvaluation evaluate(Player player, @Nullable Aetheryte source, Aetheryte destination);

        /**
         * Evaluates the cost and affordability of warping from {@code source} to each destination in {@code destinations}
         * in order (#20).
         */
        default List<WarpEvaluation> evaluateBatch(
                final Player player,
                final @Nullable Aetheryte source,
                final List<Aetheryte> destinations
        ) {
            final List<WarpEvaluation> results = new ArrayList<>(destinations.size());
            for (final Aetheryte destination : destinations) {
                results.add(evaluate(player, source, destination));
            }
            return results;
        }

        /**
         * Evaluates destinations incrementally with shared player/batch context, stopping early as soon as
         * {@code consumer} returns {@code false}.
         */
        default void evaluateBatchUntil(
                final Player player,
                final @Nullable Aetheryte source,
                final List<Aetheryte> destinations,
                final BiPredicate<Aetheryte, WarpEvaluation> consumer
        ) {
            for (final Aetheryte destination : destinations) {
                if (!consumer.test(destination, evaluate(player, source, destination))) {
                    break;
                }
            }
        }

        /**
         * Charges the warp cost on the player's entity scheduler right before teleportation.
         *
         * @return {@code true} if the charge succeeded, {@code false} if insufficient funds/resources.
         */
        default boolean charge(final Player player, final @Nullable Aetheryte source, final Aetheryte destination) {
            return evaluate(player, source, destination).allowed();
        }

        /**
         * Refunds previously charged costs if teleportation fails or is cancelled (#15).
         * Must be called on the player's entity thread.
         *
         * @return {@code true} if refund succeeded or nothing to refund, {@code false} if refund failed and should be compensated
         */
        default boolean refund(final Player player, final @Nullable Aetheryte source, final Aetheryte destination) {
            return true;
        }

        /**
         * Commits and finalizes charge state upon successful teleportation (#15).
         */
        default void commit(final Player player, final @Nullable Aetheryte source, final Aetheryte destination) {
        }

        /**
         * Pops and returns unrefunded cost items for the player and destination if refund could not be applied (#15).
         */
        default List<CostItemQuote> popPendingCharge(final Player player, final Aetheryte destination) {
            return List.of();
        }

        /**
         * Returns pending charged cost items for the player and destination without removing them (#15).
         */
        default List<CostItemQuote> peekPendingCharge(final Player player, final Aetheryte destination) {
            return List.of();
        }

        /**
         * Pops and returns any unrefunded items remaining after a failed {@link #charge} rollback (#15).
         */
        default List<CostItemQuote> popFailedChargeUnrefunded(final Player player, final Aetheryte destination) {
            return List.of();
        }
    }

    private final Plugin plugin;
    private final AetheryteRegistry registry;
    private final VariationRegistry variationRegistry;
    private volatile HologramService hologramService;
    private volatile AetheryteModelService modelService;
    private final Messages messages;
    private final IntSupplier globalMaxPerPlayerSupplier;
    private final IntSupplier globalCooldownTicksSupplier;
    private volatile DoubleSupplier globalMinDistanceSupplier = () -> 0.0;
    private volatile IntSupplier maxFavoritesPerPlayerSupplier = () -> -1;
    private record DimensionDisplayCache(
            DimensionRoutesConfig config,
            ConcurrentHashMap<String, Component> displayComponents,
            ConcurrentHashMap<String, String> plainNames
    ) {
    }

    private volatile Supplier<DimensionRoutesConfig> dimensionConfigSupplier = DimensionRoutesConfig::defaults;
    private volatile @Nullable DimensionDisplayCache dimensionDisplayCache;
    private final ToLongFunction<Player> tickSupplier;
    private final CooldownPacketSender cooldownPacketSender;
    private volatile WarpCostEvaluator costEvaluator;
    private volatile EconomyProvider economyProvider = NoopEconomyProvider.INSTANCE;
    private volatile Function<UUID, @Nullable String> ownerNameLookup = AetheryteService::defaultOwnerNameLookup;
    private volatile boolean customOwnerNameLookup = false;
    private volatile Function<String, @Nullable ResolvedPlayer> playerByNameLookup = AetheryteService::defaultPlayerByNameLookup;
    private final Set<UUID> pendingPlacements = ConcurrentHashMap.newKeySet();
    private final Set<UUID> inFlightWarps = ConcurrentHashMap.newKeySet();
    private final Map<UUID, ActiveCastSession> activeCasts = new ConcurrentHashMap<>();
    private volatile Supplier<CastSection> globalCastSupplier = CastSection::defaults;
    private volatile Supplier<CastSection> globalHubToNetworkCastSupplier = CastSection::inherit;
    private volatile Supplier<PetsWarpSection> globalPetsWarpSupplier = PetsWarpSection::defaults;
    private volatile IntSupplier maxNetworksPerPlayerSupplier = () -> -1;
    private volatile CastImmobilizeService castImmobilizeService = NoopCastImmobilizeService.INSTANCE;
    private volatile BooleanSupplier delayedVisualRefreshSupplier = () -> false;
    private volatile SoundService soundService = SoundService.noop();

    /**
     * Reasons why an in-progress warp cast can be cancelled (#65).
     */
    public enum CastCancelReason {
        MOVED,
        DAMAGED,
        INTERACT,
        DIED,
        QUIT,
        NEW_WARP,
        OUT_OF_REACH,
        OTHER
    }

    private record ActiveCastSession(
            Player player,
            @Nullable UUID playerId,
            @Nullable Aetheryte source,
            Aetheryte destination,
            World targetWorld,
            Location destinationLoc,
            CastSection.Resolved castSettings,
            AtomicInteger remainingTicks,
            AtomicBoolean cancelled,
            AtomicBoolean completed,
            AtomicReference<@Nullable ScheduledTask> taskRef
    ) {
    }
    private final Map<UUID, List<CostItemQuote>> pendingRefunds = new ConcurrentHashMap<>();
    private final PendingRefundStorage pendingRefundStorage;
    private final Object refundPersistLock = new Object();
    private final AtomicBoolean pendingRefundsDirty = new AtomicBoolean(false);
    private final AtomicLong pendingRefundMutationGeneration = new AtomicLong(0L);
    private volatile long persistedRefundGeneration = 0L;
    private final AtomicBoolean refundAsyncPersistRunning = new AtomicBoolean(false);
    private final AtomicBoolean refundPersistScheduled = new AtomicBoolean(false);
    private final Set<UUID> playersPendingPdcTrim = ConcurrentHashMap.newKeySet();
    private static final double BASE_INTERACT_REACH = 6.0;
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    /**
     * Creates a new {@link AetheryteService} with default variations, messages, and free cost evaluation.
     */
    public AetheryteService(
            final Plugin plugin,
            final AetheryteRegistry registry,
            final HologramService hologramService
    ) {
        this(plugin, registry, VariationRegistry.defaults(), hologramService, Messages.defaults(), () -> -1, () -> 0);
    }

    /**
     * Creates a new {@link AetheryteService} with a custom {@link WarpCostEvaluator}.
     */
    public AetheryteService(
            final Plugin plugin,
            final AetheryteRegistry registry,
            final HologramService hologramService,
            final WarpCostEvaluator costEvaluator
    ) {
        this(
                plugin,
                registry,
                VariationRegistry.defaults(),
                hologramService,
                Messages.defaults(),
                () -> -1,
                () -> 0,
                AetheryteService::resolveCurrentTick,
                PacketEventsHologramService::sendPlacementCooldown,
                costEvaluator
        );
    }

    /**
     * Creates a new {@link AetheryteService} with the given {@link VariationRegistry}, {@link Messages},
     * and global limit supplier.
     */
    public AetheryteService(
            final Plugin plugin,
            final AetheryteRegistry registry,
            final VariationRegistry variationRegistry,
            final HologramService hologramService,
            final Messages messages,
            final IntSupplier globalMaxPerPlayerSupplier
    ) {
        this(
                plugin,
                registry,
                variationRegistry,
                hologramService,
                messages,
                globalMaxPerPlayerSupplier,
                () -> 0
        );
    }

    /**
     * Creates a new {@link AetheryteService} with the given {@link VariationRegistry}, {@link Messages},
     * global limit supplier, and global placement cooldown supplier (#43).
     */
    public AetheryteService(
            final Plugin plugin,
            final AetheryteRegistry registry,
            final VariationRegistry variationRegistry,
            final HologramService hologramService,
            final Messages messages,
            final IntSupplier globalMaxPerPlayerSupplier,
            final IntSupplier globalCooldownTicksSupplier
    ) {
        this(
                plugin,
                registry,
                variationRegistry,
                hologramService,
                messages,
                globalMaxPerPlayerSupplier,
                globalCooldownTicksSupplier,
                AetheryteService::resolveCurrentTick,
                PacketEventsHologramService::sendPlacementCooldown,
                (player, source, destination) -> WarpEvaluation.permitted(messages.freeCostLabel(player))
        );
    }

    /**
     * Creates a new {@link AetheryteService} with full dependencies and custom {@link WarpCostEvaluator}.
     */
    public AetheryteService(
            final Plugin plugin,
            final AetheryteRegistry registry,
            final VariationRegistry variationRegistry,
            final HologramService hologramService,
            final Messages messages,
            final IntSupplier globalMaxPerPlayerSupplier,
            final WarpCostEvaluator costEvaluator
    ) {
        this(
                plugin,
                registry,
                variationRegistry,
                hologramService,
                messages,
                globalMaxPerPlayerSupplier,
                () -> 0,
                AetheryteService::resolveCurrentTick,
                PacketEventsHologramService::sendPlacementCooldown,
                costEvaluator
        );
    }

    /**
     * Creates a new {@link AetheryteService} with full dependencies including custom tick and cooldown packet suppliers.
     */
    public AetheryteService(
            final Plugin plugin,
            final AetheryteRegistry registry,
            final VariationRegistry variationRegistry,
            final HologramService hologramService,
            final Messages messages,
            final IntSupplier globalMaxPerPlayerSupplier,
            final IntSupplier globalCooldownTicksSupplier,
            final ToLongFunction<Player> tickSupplier,
            final CooldownPacketSender cooldownPacketSender,
            final WarpCostEvaluator costEvaluator
    ) {
        this(
                plugin,
                registry,
                variationRegistry,
                hologramService,
                NoopAetheryteModelService.INSTANCE,
                messages,
                globalMaxPerPlayerSupplier,
                globalCooldownTicksSupplier,
                tickSupplier,
                cooldownPacketSender,
                costEvaluator
        );
    }

    /**
     * Creates a new {@link AetheryteService} with full dependencies including {@link AetheryteModelService} (#46).
     */
    public AetheryteService(
            final Plugin plugin,
            final AetheryteRegistry registry,
            final VariationRegistry variationRegistry,
            final HologramService hologramService,
            final AetheryteModelService modelService,
            final Messages messages,
            final IntSupplier globalMaxPerPlayerSupplier,
            final IntSupplier globalCooldownTicksSupplier,
            final ToLongFunction<Player> tickSupplier,
            final CooldownPacketSender cooldownPacketSender,
            final WarpCostEvaluator costEvaluator
    ) {
        this(
                plugin,
                registry,
                variationRegistry,
                hologramService,
                modelService,
                messages,
                globalMaxPerPlayerSupplier,
                globalCooldownTicksSupplier,
                () -> 0.0,
                tickSupplier,
                cooldownPacketSender,
                costEvaluator
        );
    }

    /**
     * Creates a new {@link AetheryteService} with full dependencies including minimum placement distance supplier.
     */
    public AetheryteService(
            final Plugin plugin,
            final AetheryteRegistry registry,
            final VariationRegistry variationRegistry,
            final HologramService hologramService,
            final AetheryteModelService modelService,
            final Messages messages,
            final IntSupplier globalMaxPerPlayerSupplier,
            final IntSupplier globalCooldownTicksSupplier,
            final DoubleSupplier globalMinDistanceSupplier,
            final ToLongFunction<Player> tickSupplier,
            final CooldownPacketSender cooldownPacketSender,
            final WarpCostEvaluator costEvaluator
    ) {
        this(
                plugin,
                registry,
                variationRegistry,
                hologramService,
                modelService,
                messages,
                globalMaxPerPlayerSupplier,
                globalCooldownTicksSupplier,
                globalMinDistanceSupplier,
                tickSupplier,
                cooldownPacketSender,
                costEvaluator,
                resolveDefaultRefundStorage(plugin)
        );
    }

    /**
     * Creates a new {@link AetheryteService} with full dependencies including minimum placement distance supplier
     * and custom pending refund storage (#15).
     */
    public AetheryteService(
            final Plugin plugin,
            final AetheryteRegistry registry,
            final VariationRegistry variationRegistry,
            final HologramService hologramService,
            final AetheryteModelService modelService,
            final Messages messages,
            final IntSupplier globalMaxPerPlayerSupplier,
            final IntSupplier globalCooldownTicksSupplier,
            final DoubleSupplier globalMinDistanceSupplier,
            final ToLongFunction<Player> tickSupplier,
            final CooldownPacketSender cooldownPacketSender,
            final WarpCostEvaluator costEvaluator,
            final PendingRefundStorage pendingRefundStorage
    ) {
        this.plugin = plugin;
        this.registry = registry;
        this.variationRegistry = variationRegistry;
        this.hologramService = hologramService;
        this.modelService = modelService;
        this.messages = messages;
        this.globalMaxPerPlayerSupplier = globalMaxPerPlayerSupplier;
        this.globalCooldownTicksSupplier = globalCooldownTicksSupplier;
        this.globalMinDistanceSupplier = globalMinDistanceSupplier != null ? globalMinDistanceSupplier : () -> 0.0;
        this.tickSupplier = tickSupplier;
        this.cooldownPacketSender = cooldownPacketSender;
        this.costEvaluator = costEvaluator;
        this.pendingRefundStorage = pendingRefundStorage != null ? pendingRefundStorage : PendingRefundStorage.noop();
        this.pendingRefunds.putAll(this.pendingRefundStorage.load());
    }

    private static PendingRefundStorage resolveDefaultRefundStorage(final Plugin plugin) {
        if (plugin == null || plugin.getDataFolder() == null) {
            return PendingRefundStorage.noop();
        }
        return new PendingRefundStorage(
                plugin.getDataFolder().toPath().resolve("pending_refunds.yml"),
                plugin.getSLF4JLogger()
        );
    }

    /**
     * Returns the global minimum placement distance supplier.
     */
    public DoubleSupplier globalMinDistanceSupplier() {
        return globalMinDistanceSupplier;
    }

    /**
     * Updates the global minimum placement distance supplier on reload.
     */
    public void setGlobalMinDistanceSupplier(final DoubleSupplier globalMinDistanceSupplier) {
        this.globalMinDistanceSupplier = globalMinDistanceSupplier != null ? globalMinDistanceSupplier : () -> 0.0;
    }

    /**
     * Updates the global maximum favorites per player supplier on reload.
     */
    public void setMaxFavoritesPerPlayerSupplier(final IntSupplier maxFavoritesPerPlayerSupplier) {
        this.maxFavoritesPerPlayerSupplier = maxFavoritesPerPlayerSupplier != null
                ? maxFavoritesPerPlayerSupplier
                : () -> -1;
    }

    /**
     * Returns the active per-dimension configuration.
     */
    public DimensionRoutesConfig dimensionConfig() {
        final DimensionRoutesConfig resolved = dimensionConfigSupplier.get();
        return resolved != null ? resolved : DimensionRoutesConfig.defaults();
    }

    /**
     * Updates the dimension configuration supplier on reload (#63).
     */
    public void setDimensionConfigSupplier(final Supplier<DimensionRoutesConfig> dimensionConfigSupplier) {
        this.dimensionConfigSupplier = dimensionConfigSupplier != null
                ? dimensionConfigSupplier
                : DimensionRoutesConfig::defaults;
        this.dimensionDisplayCache = null;
    }

    /**
     * Updates the global per-player network limit supplier (#27).
     */
    public void setMaxNetworksPerPlayerSupplier(final IntSupplier maxNetworksPerPlayerSupplier) {
        this.maxNetworksPerPlayerSupplier = maxNetworksPerPlayerSupplier != null
                ? maxNetworksPerPlayerSupplier
                : () -> -1;
    }

    /**
     * Updates the supplier providing global leashed entity (pet) warping settings (#22).
     */
    public void setGlobalPetsWarpSupplier(final Supplier<PetsWarpSection> globalPetsWarpSupplier) {
        this.globalPetsWarpSupplier = globalPetsWarpSupplier != null
                ? globalPetsWarpSupplier
                : PetsWarpSection::defaults;
    }

    private PetsWarpSection.Resolved resolveEffectivePetsSettings(final @Nullable Aetheryte source) {
        final PetsWarpSection global = globalPetsWarpSupplier.get();
        if (source != null) {
            return variationRegistry.getOrDefault(source.variation()).warp().pets().resolve(global);
        }
        return global.resolveGlobal();
    }

    /**
     * Returns the configured global maximum number of Aetheryte networks per player ({@code <= 0} means unlimited).
     */
    public int getMaxNetworksPerPlayer() {
        return maxNetworksPerPlayerSupplier.getAsInt();
    }

    /**
     * Updates whether delayed 5-tick and 20-tick visual refresh fallback is enabled (#70).
     */
    public void setDelayedVisualRefreshSupplier(final BooleanSupplier delayedVisualRefreshSupplier) {
        this.delayedVisualRefreshSupplier = delayedVisualRefreshSupplier != null
                ? delayedVisualRefreshSupplier
                : () -> false;
    }

    /**
     * Resolves a world's live name when loaded, falling back to the stored name (#63).
     */
    public static String resolveWorldName(final UUID worldId, final String fallbackWorldName) {
        if (Bukkit.getServer() != null) {
            final World loaded = Bukkit.getWorld(worldId);
            if (loaded != null) {
                return loaded.getName();
            }
        }
        return fallbackWorldName;
    }

    /**
     * Resolves a dimension's UI display component from {@link DimensionRoutesConfig}, parsing MiniMessage only
     * when a non-blank {@code display-name} is configured and keeping raw world names literal (#63).
     */
    public static Component resolveDimensionDisplayComponent(
            final DimensionRoutesConfig dimensions,
            final String worldName
    ) {
        final DimensionWorldConfig worldConfig = dimensions.worldConfig(worldName);
        if (worldConfig.displayName() != null && !worldConfig.displayName().isBlank()) {
            return MINI_MESSAGE.deserialize(worldConfig.displayName());
        }
        return Component.text(worldName);
    }

    private DimensionDisplayCache activeDimensionDisplayCache() {
        final DimensionRoutesConfig active = dimensionConfig();
        DimensionDisplayCache cache = this.dimensionDisplayCache;
        if (cache == null || !cache.config().equals(active)) {
            cache = new DimensionDisplayCache(active, new ConcurrentHashMap<>(), new ConcurrentHashMap<>());
            this.dimensionDisplayCache = cache;
        }
        return cache;
    }

    /**
     * Resolves a dimension's UI display component using the active configuration (#63).
     */
    public Component resolveDimensionDisplayComponent(final String worldName) {
        final DimensionDisplayCache cache = activeDimensionDisplayCache();
        final Component cached = cache.displayComponents().get(worldName);
        if (cached != null) {
            return cached;
        }
        return cache.displayComponents().computeIfAbsent(
                worldName,
                name -> resolveDimensionDisplayComponent(cache.config(), name)
        );
    }

    /**
     * Resolves a dimension's UI display component by world UUID with fallback name (#63).
     */
    public Component resolveDimensionDisplayComponent(final UUID worldId, final String fallbackWorldName) {
        return resolveDimensionDisplayComponent(resolveWorldName(worldId, fallbackWorldName));
    }

    /**
     * Resolves the plain-text form of a dimension's display name for search and sorting (#63).
     */
    public String resolveDimensionPlainName(final String worldName) {
        final DimensionDisplayCache cache = activeDimensionDisplayCache();
        final String cached = cache.plainNames().get(worldName);
        if (cached != null) {
            return cached;
        }
        return cache.plainNames().computeIfAbsent(
                worldName,
                name -> PlainTextComponentSerializer.plainText().serialize(
                        cache.displayComponents().computeIfAbsent(
                                name,
                                n -> resolveDimensionDisplayComponent(cache.config(), n)
                        )
                )
        );
    }

    /**
     * Checks whether the player may use Aetherytes in {@code worldName} (bypassing via permission) (#63).
     */
    public boolean isDimensionUseAllowed(final Player player, final String worldName) {
        return Permissions.canBypassDimension(player) || dimensionConfig().isUseAllowed(worldName);
    }

    /**
     * Checks whether Aetheryte placement is allowed in {@code world} for {@code player} (#63).
     */
    public Optional<Component> checkPlacementDimension(final Player player, final World world) {
        final String worldName = world.getName();
        if (Permissions.canBypassDimension(player) || dimensionConfig().isPlaceAllowed(worldName)) {
            return Optional.empty();
        }
        return Optional.of(messages.errorDimensionPlaceDisabled(player, resolveDimensionDisplayComponent(worldName)));
    }

    /**
     * Returns the configured maximum number of favorites per player (-1 for unlimited, 0 to disable).
     */
    public int getMaxFavoritesPerPlayer() {
        return Math.max(-1, maxFavoritesPerPlayerSupplier.getAsInt());
    }

    /**
     * Returns the effective minimum placement distance for the given variation.
     */
    public double effectiveMinDistance(final String variationId) {
        final AetheryteVariation var = variationRegistry.getOrDefault(variationId);
        return var.placement().minDistanceOrDefault(globalMinDistanceSupplier.getAsDouble());
    }

    /**
     * Checks whether an Aetheryte can be placed at the specified position without violating minimum distance constraints.
     */
    public Optional<Component> checkPlacementDistance(
            final Player player,
            final World world,
            final int x,
            final int y,
            final int z,
            final String variationId
    ) {
        if (Permissions.canBypassPlacementDistance(player)) {
            return Optional.empty();
        }
        final double minDistance = effectiveMinDistance(variationId);
        if (minDistance <= 0.0) {
            return Optional.empty();
        }
        final Optional<Aetheryte> nearby = registry.findWithinDistance(world.getUID(), x, y, z, minDistance);
        if (nearby.isPresent()) {
            final Component distComp = Component.text(String.format(java.util.Locale.ROOT, "%.1f", minDistance));
            return Optional.of(messages.get(player, MessageKey.ERROR_PLACEMENT_TOO_CLOSE, Placeholder.component("distance", distComp)));
        }
        return Optional.empty();
    }

    /**
     * Resolves the current epoch tick for placement cooldown calculation (wall-clock monotonic, 50ms per tick) (#43).
     */
    public static long resolveCurrentTick(final Player player) {
        return System.currentTimeMillis() / 50L;
    }

    /**
     * Cleans up transient in-flight placement reservations and any active warp cast for the given player UUID (#43, #65).
     */
    public void removePlayer(final UUID playerId) {
        pendingPlacements.remove(playerId);
        final ActiveCastSession session = activeCasts.remove(playerId);
        if (session != null && session.cancelled.compareAndSet(false, true)) {
            final ScheduledTask task = session.taskRef.get();
            if (task != null) {
                task.cancel();
            }
            modelService.stopPlayerAnimation(session.player);
            if (session.castSettings.immobilize()) {
                castImmobilizeService.release(session.player);
            }
        }
        inFlightWarps.remove(playerId);
    }

    /**
     * Sets the service responsible for playing global and per-variation event and ambient sounds (#77).
     */
    public void setSoundService(final SoundService soundService) {
        this.soundService = soundService != null ? soundService : SoundService.noop();
    }

    /**
     * Returns the active {@link SoundService} (#77).
     */
    public SoundService soundService() {
        return soundService;
    }

    /**
     * Sets the service responsible for immobilizing casting players (#67).
     */
    public void setCastImmobilizeService(final CastImmobilizeService castImmobilizeService) {
        this.castImmobilizeService = castImmobilizeService != null
                ? castImmobilizeService
                : NoopCastImmobilizeService.INSTANCE;
    }

    /**
     * Sets the supplier for global warp casting configuration (#65).
     */
    public void setGlobalCastSupplier(final Supplier<CastSection> globalCastSupplier) {
        this.globalCastSupplier = globalCastSupplier;
    }

    /**
     * Sets the supplier for global Hub-to-network warp casting overrides (#86).
     */
    public void setGlobalHubToNetworkCastSupplier(final Supplier<CastSection> globalHubToNetworkCastSupplier) {
        this.globalHubToNetworkCastSupplier = globalHubToNetworkCastSupplier;
    }

    /**
     * Returns whether the given player currently has an active warp cast in progress (#65).
     */
    public boolean isCasting(final UUID playerId) {
        final ActiveCastSession session = activeCasts.get(playerId);
        return session != null && !session.cancelled.get() && !session.completed.get();
    }

    /**
     * Cancels the player's active cast if movement cancellation is enabled (#65).
     */
    public void onPlayerMoveDuringCast(final Player player) {
        cancelCastIfConfigured(player, CastSection.Resolved::cancelOnMove, CastCancelReason.MOVED);
    }

    /**
     * Cancels the player's active cast if damage cancellation is enabled (#65).
     */
    public void onPlayerDamageDuringCast(final Player player) {
        cancelCastIfConfigured(player, CastSection.Resolved::cancelOnDamage, CastCancelReason.DAMAGED);
    }

    /**
     * Cancels the player's active cast if non-Aetheryte interaction cancellation is enabled.
     */
    public void onPlayerInteractDuringCast(final Player player) {
        cancelCastIfConfigured(player, CastSection.Resolved::cancelOnInteract, CastCancelReason.INTERACT);
    }

    private void cancelCastIfConfigured(
            final Player player,
            final Predicate<CastSection.Resolved> condition,
            final CastCancelReason reason
    ) {
        final UUID playerId = player.getUniqueId();
        if (playerId == null) {
            return;
        }
        final ActiveCastSession session = activeCasts.get(playerId);
        if (session != null && condition.test(session.castSettings)) {
            cancelCast(player, reason);
        }
    }

    /**
     * Cancels an active warp cast for {@code player} if one is in progress (#65).
     *
     * @return {@code true} if an active cast was cancelled
     */
    public boolean cancelCast(final Player player, final CastCancelReason reason) {
        final UUID playerId = player.getUniqueId();
        if (playerId == null) {
            return false;
        }
        final ActiveCastSession session = activeCasts.get(playerId);
        if (session == null || session.completed.get() || !session.cancelled.compareAndSet(false, true)) {
            return false;
        }
        activeCasts.remove(playerId, session);
        inFlightWarps.remove(playerId);
        final ScheduledTask task = session.taskRef.get();
        if (task != null) {
            task.cancel();
        }
        modelService.stopPlayerAnimation(player);
        if (session.castSettings.immobilize()) {
            castImmobilizeService.release(player);
        }
        if (reason != CastCancelReason.QUIT && reason != CastCancelReason.NEW_WARP && player.isOnline()) {
            final MessageKey key = switch (reason) {
                case MOVED -> MessageKey.WARP_CAST_CANCELLED_MOVE;
                case DAMAGED -> MessageKey.WARP_CAST_CANCELLED_DAMAGE;
                case OUT_OF_REACH -> MessageKey.ERROR_TOO_FAR;
                case INTERACT, DIED, OTHER, QUIT, NEW_WARP -> MessageKey.WARP_CAST_CANCELLED;
            };
            messages.send(player, key);
            final String cancelVariation = session.source != null
                    ? session.source.variation()
                    : session.destination.variation();
            soundService.playToPlayer(player, SoundEventType.WARP_CAST_CANCEL, cancelVariation);
        }
        return true;
    }

    /**
     * Cancels all active warp casts (e.g. on plugin disable or reload) (#65).
     */
    public void cancelAllCasts() {
        for (final UUID playerId : List.copyOf(activeCasts.keySet())) {
            final ActiveCastSession session = activeCasts.get(playerId);
            if (session != null) {
                cancelCast(session.player, CastCancelReason.OTHER);
            }
        }
        castImmobilizeService.releaseAll();
    }

    /**
     * Returns the backing {@link AetheryteRegistry}.
     */
    public AetheryteRegistry registry() {
        return registry;
    }

    /**
     * Returns the backing {@link VariationRegistry}.
     */
    public VariationRegistry variationRegistry() {
        return variationRegistry;
    }

    /**
     * Returns the active {@link HologramService}.
     */
    public HologramService hologramService() {
        return hologramService;
    }

    /**
     * Updates the active {@link HologramService} reference when {@code hologram.enabled} changes on reload.
     */
    public void setHologramService(final HologramService hologramService) {
        this.hologramService = hologramService;
    }

    /**
     * Returns the active {@link AetheryteModelService} (#46).
     */
    public AetheryteModelService modelService() {
        return modelService;
    }

    /**
     * Updates the active {@link AetheryteModelService} reference on reload (#46).
     */
    public void setModelService(final AetheryteModelService modelService) {
        this.modelService = modelService;
    }

    /**
     * Returns the active {@link WarpCostEvaluator}.
     */
    public WarpCostEvaluator costEvaluator() {
        return costEvaluator;
    }

    /**
     * Updates the active {@link WarpCostEvaluator} on reload.
     */
    public void setCostEvaluator(final WarpCostEvaluator costEvaluator) {
        this.costEvaluator = costEvaluator;
    }

    /**
     * Returns the active {@link EconomyProvider}.
     */
    public EconomyProvider economyProvider() {
        return economyProvider;
    }

    /**
     * Updates the active {@link EconomyProvider} on reload (#16).
     */
    public void setEconomyProvider(final EconomyProvider economyProvider) {
        this.economyProvider = economyProvider;
    }

    /**
     * Checks whether the player is in the same world and within interaction reach of the given Aetheryte,
     * scaling the reach allowance by the variation hitbox dimensions (#40).
     */
    public boolean isWithinReach(final Player player, final Aetheryte aetheryte) {
        final Location loc = player.getLocation();
        if (loc == null) {
            return false;
        }
        final World world = loc.getWorld();
        if (world == null || !world.getUID().equals(aetheryte.worldId())) {
            return false;
        }
        final AetheryteVariation variation = variationRegistry.getOrDefault(aetheryte.variation());
        final double hitboxAllowance = Math.max(variation.hitbox().width(), variation.hitbox().height());
        final double maxReach = BASE_INTERACT_REACH + hitboxAllowance;
        return loc.distanceSquared(aetheryte.markerLocation(world)) <= maxReach * maxReach;
    }

    /**
     * Processes any pending placement or warp cost refunds for a reconnecting player (#15).
     */
    public void processPendingRefunds(final Player player) {
        final List<CostItemQuote> items = pendingRefunds.get(player.getUniqueId());
        if (items == null || items.isEmpty()) {
            return;
        }
        final ScheduledTask task = player.getScheduler().run(plugin, t -> {
            final List<CostItemQuote> currentItems = pendingRefunds.get(player.getUniqueId());
            if (currentItems == null || currentItems.isEmpty()) {
                return;
            }
            final PersistentDataContainer pdc = player.getPersistentDataContainer();
            final List<String> existingProcessed = pdc != null
                    ? pdc.get(PROCESSED_REFUNDS_KEY, PersistentDataType.LIST.strings())
                    : null;
            final List<String> processedList = existingProcessed != null ? new ArrayList<>(existingProcessed) : new ArrayList<>();

            final List<CostItemQuote> snapshot = new ArrayList<>(currentItems);
            final List<CostItemQuote> toRefund = new ArrayList<>();
            for (final CostItemQuote item : snapshot) {
                final UUID txId = item.transactionId();
                if (txId != null && processedList.contains(txId.toString())) {
                    // Already deposited prior to a crash or storage save failure; remove without re-depositing
                    currentItems.remove(item);
                } else {
                    toRefund.add(item);
                }
            }

            boolean allSuccess = true;
            if (!toRefund.isEmpty()) {
                final CostQuote quote = new CostQuote(toRefund, true);
                final CostBundle.RefundResult result = new CostBundle(List.of()).refundWithResult(player, quote, economyProvider);
                allSuccess = result.success();
                for (final CostItemQuote refundedItem : result.refundedItems()) {
                    currentItems.remove(refundedItem);
                    final UUID txId = refundedItem.transactionId();
                    if (txId != null) {
                        final String txIdStr = txId.toString();
                        if (!processedList.contains(txIdStr)) {
                            processedList.add(txIdStr);
                        }
                    }
                }
                if (pdc != null && !result.refundedItems().isEmpty()) {
                    pdc.set(PROCESSED_REFUNDS_KEY, PersistentDataType.LIST.strings(), processedList);
                    if (processedList.size() > MAX_TRACKED_PROCESSED_REFUNDS) {
                        playersPendingPdcTrim.add(player.getUniqueId());
                    }
                }
            }
            pendingRefunds.computeIfPresent(player.getUniqueId(), (k, list) -> list.isEmpty() ? null : list);
            markPendingRefundsDirtyAndPersist();
            if (allSuccess) {
                plugin.getSLF4JLogger().info("Processed pending placement cost refund for returning player {}", player.getName());
            } else {
                plugin.getSLF4JLogger().warn("Partially or wholly failed to process pending cost refund for player {}", player.getName());
            }
        }, () -> {
            // Player retired / disconnected before execution; keep pendingRefunds intact
        });
        if (task == null) {
            plugin.getSLF4JLogger().warn("Could not schedule pending refund task for player {}", player.getName());
        }
    }

    /**
     * Returns the active {@link PendingRefundStorage} (#15).
     */
    public PendingRefundStorage pendingRefundStorage() {
        return pendingRefundStorage;
    }

    private void recordPendingRefund(final UUID playerId, final List<CostItemQuote> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        final List<CostItemQuote> stamped = new ArrayList<>(items.size());
        for (final CostItemQuote item : items) {
            stamped.add(item.transactionId() != null ? item : item.withTransactionId(UUID.randomUUID()));
        }
        pendingRefunds.compute(playerId, (k, existing) -> {
            final List<CostItemQuote> list = existing != null ? existing : new CopyOnWriteArrayList<>();
            list.addAll(stamped);
            return list;
        });
        markPendingRefundsDirtyAndPersist();
    }

    /**
     * Synchronously flushes any unpersisted pending refunds to disk, e.g., during plugin shutdown (#15).
     *
     * @return {@code true} if no pending refunds remain dirty or persistence succeeded, {@code false} otherwise
     */
    public boolean flushPendingRefunds() {
        return savePendingRefundsLoop();
    }

    /**
     * Returns the number of players currently awaiting a pending refund.
     */
    public int pendingRefundPlayerCount() {
        return pendingRefunds.size();
    }

    /**
     * Returns the total number of unrefunded cost items across all players.
     */
    public int pendingRefundItemCount() {
        int total = 0;
        for (final List<CostItemQuote> list : pendingRefunds.values()) {
            if (list != null) {
                total += list.size();
            }
        }
        return total;
    }

    private void markPendingRefundsDirtyAndPersist() {
        pendingRefundMutationGeneration.incrementAndGet();
        pendingRefundsDirty.set(true);
        scheduleImmediateAsyncPendingRefundPersist();
    }

    private void scheduleImmediateAsyncPendingRefundPersist() {
        if (!pendingRefundsDirty.get() || !refundAsyncPersistRunning.compareAndSet(false, true)) {
            return;
        }
        final org.bukkit.Server server = plugin.getServer();
        if (server == null || server.getAsyncScheduler() == null || !plugin.isEnabled()) {
            refundAsyncPersistRunning.set(false);
            plugin.getSLF4JLogger().warn(
                    "AsyncScheduler is unavailable while persisting pending refunds; leaving dirty state for flush on shutdown."
            );
            return;
        }
        try {
            server.getAsyncScheduler().runNow(plugin, task -> {
                boolean saved = false;
                try {
                    saved = savePendingRefundsLoop();
                    if (!saved) {
                        plugin.getSLF4JLogger().error("Failed to persist pending refunds to disk; scheduling background retries.");
                        schedulePendingRefundRetry(0);
                    }
                } finally {
                    refundAsyncPersistRunning.set(false);
                    if (saved && pendingRefundsDirty.get()) {
                        scheduleImmediateAsyncPendingRefundPersist();
                    }
                }
            });
        } catch (final Throwable t) {
            refundAsyncPersistRunning.set(false);
            plugin.getSLF4JLogger().error("Failed to schedule async pending refund persistence; scheduling retry.", t);
            schedulePendingRefundRetry(0);
        }
    }

    private boolean savePendingRefundsLoop() {
        synchronized (refundPersistLock) {
            while (pendingRefundsDirty.getAndSet(false)) {
                final long targetGeneration = pendingRefundMutationGeneration.get();
                if (!pendingRefundStorage.save(pendingRefunds)) {
                    pendingRefundsDirty.set(true);
                    return false;
                }
                persistedRefundGeneration = targetGeneration;
            }
            trimProcessedRefundsForPendingPlayers(persistedRefundGeneration);
            return true;
        }
    }

    private void schedulePendingRefundRetry(final int attempt) {
        if (!pendingRefundsDirty.get() || !refundPersistScheduled.compareAndSet(false, true)) {
            return;
        }
        final org.bukkit.Server server = plugin.getServer();
        if (server == null || server.getAsyncScheduler() == null || !plugin.isEnabled()) {
            refundPersistScheduled.set(false);
            return;
        }
        final long delaySeconds = Math.min(60L, 5L * (1L << Math.min(attempt, 4)));
        try {
            server.getAsyncScheduler().runDelayed(plugin, t -> {
                refundPersistScheduled.set(false);
                if (!pendingRefundsDirty.get()) {
                    return;
                }
                if (savePendingRefundsLoop()) {
                    plugin.getSLF4JLogger().info("Successfully persisted pending refunds after {} retry attempt(s).", attempt + 1);
                    return;
                }
                final int nextAttempt = attempt + 1;
                if (nextAttempt == 5 || nextAttempt % 10 == 0) {
                    plugin.getSLF4JLogger().error(
                            "Still unable to persist pending refunds to disk after {} attempts; continuing background retries.",
                            nextAttempt
                    );
                }
                schedulePendingRefundRetry(nextAttempt);
            }, delaySeconds, java.util.concurrent.TimeUnit.SECONDS);
        } catch (final Throwable t) {
            refundPersistScheduled.set(false);
            plugin.getSLF4JLogger().error("Failed to schedule pending refund persistence retry.", t);
        }
    }

    private void trimProcessedRefundsForPendingPlayers(final long scheduledGeneration) {
        if (playersPendingPdcTrim.isEmpty() || !plugin.isEnabled()) {
            return;
        }
        final org.bukkit.Server server = plugin.getServer();
        if (server == null) {
            return;
        }
        final List<UUID> snapshot = new ArrayList<>(playersPendingPdcTrim);
        for (final UUID playerId : snapshot) {
            final Player player = server.getPlayer(playerId);
            if (player == null || player.getScheduler() == null) {
                continue;
            }
            try {
                player.getScheduler().run(plugin, t -> {
                    if (pendingRefundsDirty.get()
                            || persistedRefundGeneration != scheduledGeneration
                            || pendingRefundMutationGeneration.get() != scheduledGeneration) {
                        return;
                    }
                    final PersistentDataContainer pdc = player.getPersistentDataContainer();
                    if (pdc == null) {
                        playersPendingPdcTrim.remove(playerId);
                        return;
                    }
                    final List<String> existing = pdc.get(PROCESSED_REFUNDS_KEY, PersistentDataType.LIST.strings());
                    if (existing == null || existing.size() <= MAX_TRACKED_PROCESSED_REFUNDS) {
                        playersPendingPdcTrim.remove(playerId);
                        return;
                    }
                    final List<String> trimmed = new ArrayList<>(
                            existing.subList(existing.size() - MAX_TRACKED_PROCESSED_REFUNDS, existing.size())
                    );
                    pdc.set(PROCESSED_REFUNDS_KEY, PersistentDataType.LIST.strings(), trimmed);
                    playersPendingPdcTrim.remove(playerId);
                }, null);
            } catch (final Throwable ignored) {
                // Plugin may be shutting down between isEnabled() check and task registration
            }
        }
    }

    /**
     * Returns the active {@link Messages} service.
     */
    public Messages messages() {
        return messages;
    }

    /**
     * Overrides the fallback UUID-to-name lookup used when an {@link Aetheryte} has no cached {@code ownerName} (#53).
     */
    public void setOwnerNameLookup(final Function<UUID, @Nullable String> ownerNameLookup) {
        this.ownerNameLookup = ownerNameLookup != null ? ownerNameLookup : AetheryteService::defaultOwnerNameLookup;
        this.customOwnerNameLookup = ownerNameLookup != null;
    }

    private static @Nullable String defaultOwnerNameLookup(final UUID ownerId) {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            final Player online = Bukkit.getPlayer(ownerId);
            if (online != null) {
                return online.getName();
            }
            final OfflinePlayer offline = Bukkit.getOfflinePlayer(ownerId);
            return offline != null ? offline.getName() : null;
        } catch (final Throwable ignored) {
            return null;
        }
    }

    /**
     * Resolves a human-readable owner name for {@code aetheryte}, falling back to a localized unknown label (#53).
     */
    public String resolveOwnerName(final Aetheryte aetheryte, final CommandSender viewer) {
        return resolveOwnerName(aetheryte, viewer, null);
    }

    /**
     * Resolves a human-readable owner name using an optional per-render cache to avoid repeated lookups (#53).
     */
    public String resolveOwnerName(
            final Aetheryte aetheryte,
            final CommandSender viewer,
            @Nullable final Map<UUID, String> cache
    ) {
        final UUID ownerId = aetheryte.ownerId();
        if (cache != null) {
            final String cached = cache.get(ownerId);
            if (cached != null) {
                return cached;
            }
        }
        String resolved = null;
        try {
            if (Bukkit.getServer() != null) {
                final Player online = Bukkit.getPlayer(ownerId);
                if (online != null) {
                    resolved = online.getName();
                }
            }
        } catch (final Throwable ignored) {
            // Fall back to stored name / lookup in unit test environments
        }
        if (resolved == null || resolved.isBlank()) {
            resolved = aetheryte.ownerName();
        }
        if ((resolved == null || resolved.isBlank()) && customOwnerNameLookup) {
            resolved = ownerNameLookup.apply(ownerId);
        }
        final String finalName = (resolved != null && !resolved.isBlank())
                ? resolved
                : messages.unknownOwnerPlain(viewer);
        if (cache != null) {
            cache.put(ownerId, finalName);
        }
        return finalName;
    }

    /**
     * Resolves a human-readable player name for any player UUID (e.g. invitee lists), falling back to localized unknown (#24).
     */
    public String resolvePlayerName(final UUID playerId, final CommandSender viewer) {
        String resolved = null;
        try {
            if (Bukkit.getServer() != null) {
                final Player online = Bukkit.getPlayer(playerId);
                if (online != null) {
                    resolved = online.getName();
                }
            }
        } catch (final Throwable ignored) {
            // Fall back to ownerNameLookup in test environments
        }
        if (resolved == null || resolved.isBlank()) {
            resolved = ownerNameLookup.apply(playerId);
        }
        return (resolved != null && !resolved.isBlank())
                ? resolved
                : PlainTextComponentSerializer.plainText().serialize(messages.get(viewer, MessageKey.DIALOG_WARP_UNKNOWN_OWNER));
    }

    /**
     * Lazily refreshes the stored {@code ownerName} when the owner interacts with their own Aetheryte after a rename (#53).
     */
    public Aetheryte refreshOwnerNameIfNeeded(final Player player, final Aetheryte aetheryte) {
        if (!aetheryte.ownerId().equals(player.getUniqueId())) {
            return aetheryte;
        }
        final String currentName = player.getName();
        if (currentName.equals(aetheryte.ownerName())) {
            return aetheryte;
        }
        final Aetheryte updatedPreview = aetheryte.withOwnerName(currentName);
        try {
            if (Bukkit.getServer() == null) {
                return updatedPreview;
            }
            final World world = Bukkit.getWorld(aetheryte.worldId());
            if (world == null) {
                return updatedPreview;
            }
            final UUID expectedOwnerId = player.getUniqueId();
            Bukkit.getRegionScheduler().execute(plugin, aetheryte.blockLocation(world), () -> {
                final Optional<Aetheryte> updated = registry.update(
                        world,
                        aetheryte.id(),
                        a -> a.ownerId().equals(expectedOwnerId) ? a.withOwnerName(currentName) : a
                );
                updated.filter(value -> value.ownerId().equals(expectedOwnerId) && currentName.equals(value.ownerName()))
                        .ifPresent(value -> updateMarkerDataAt(world, value));
            });
        } catch (final Throwable ignored) {
            // Non-fatal in test environments without a live Bukkit server/scheduler
        }
        return updatedPreview;
    }

    /**
     * Overrides the player name-to-identity lookup used for Admin ownership transfers (#57).
     */
    public void setPlayerByNameLookup(final Function<String, @Nullable ResolvedPlayer> playerByNameLookup) {
        this.playerByNameLookup = playerByNameLookup != null ? playerByNameLookup : AetheryteService::defaultPlayerByNameLookup;
    }

    private static @Nullable ResolvedPlayer defaultPlayerByNameLookup(final String playerName) {
        if (playerName == null || playerName.isBlank()) {
            return null;
        }
        final String trimmed = playerName.strip();
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            final Player online = Bukkit.getPlayerExact(trimmed);
            if (online != null) {
                return new ResolvedPlayer(online.getUniqueId(), online.getName());
            }
            final OfflinePlayer offline = Bukkit.getOfflinePlayerIfCached(trimmed);
            if (offline != null && offline.getName() != null) {
                return new ResolvedPlayer(offline.getUniqueId(), offline.getName());
            }
            return null;
        } catch (final Throwable ignored) {
            return null;
        }
    }

    private record FavoriteEntry(UUID id, @Nullable UUID worldId) {
        String serialize() {
            return worldId != null ? id + ":" + worldId : id.toString();
        }
    }

    private record LoadedFavorites(Map<UUID, FavoriteEntry> entries, boolean changedOnRead) {
    }

    /**
     * Returns the player's favorited Aetheryte UUIDs from their PDC, excluding entries confirmed deleted in loaded worlds (#56).
     */
    public Set<UUID> getFavorites(final Player player) {
        final PersistentDataContainer pdc = player.getPersistentDataContainer();
        if (pdc == null) {
            return Set.of();
        }
        return Set.copyOf(loadFavorites(pdc).entries().keySet());
    }

    /**
     * Returns whether {@code aetheryteId} is favorited by {@code player} (#56).
     */
    public boolean isFavorite(final Player player, final UUID aetheryteId) {
        return getFavorites(player).contains(aetheryteId);
    }

    /**
     * Toggles favorite state for {@code aetheryteId} in {@code player}'s PDC and returns the new state (#56).
     */
    public boolean toggleFavorite(final Player player, final UUID aetheryteId) {
        final PersistentDataContainer pdc = player.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        final LoadedFavorites loaded = loadFavorites(pdc);
        final Map<UUID, FavoriteEntry> updated = loaded.entries();
        final boolean added;
        if (updated.containsKey(aetheryteId)) {
            updated.remove(aetheryteId);
            added = false;
        } else {
            final Optional<Aetheryte> liveTarget = registry.getById(aetheryteId);
            if (registry.hasLoadedWorlds() && liveTarget.isEmpty()) {
                if (loaded.changedOnRead()) {
                    writeFavorites(pdc, updated);
                }
                messages.send(player, MessageKey.ERROR_NOT_FOUND);
                return false;
            }
            final int maxFavorites = getMaxFavoritesPerPlayer();
            if (maxFavorites >= 0 && updated.size() >= maxFavorites) {
                if (loaded.changedOnRead()) {
                    writeFavorites(pdc, updated);
                }
                messages.send(
                        player,
                        MessageKey.ERROR_FAVORITES_LIMIT_REACHED,
                        Placeholder.unparsed("max", Integer.toString(maxFavorites))
                );
                return false;
            }
            updated.put(aetheryteId, new FavoriteEntry(aetheryteId, liveTarget.map(Aetheryte::worldId).orElse(null)));
            added = true;
        }
        writeFavorites(pdc, updated);
        return added;
    }

    private LoadedFavorites loadFavorites(final PersistentDataContainer pdc) {
        final List<String> raw = pdc.get(FAVORITES_KEY, PersistentDataType.LIST.strings());
        if (raw == null || raw.isEmpty()) {
            return new LoadedFavorites(new LinkedHashMap<>(), false);
        }
        final Map<UUID, FavoriteEntry> valid = new LinkedHashMap<>(raw.size());
        final boolean hasLoadedWorlds = registry.hasLoadedWorlds();
        boolean changed = false;
        for (final String entryStr : raw) {
            final FavoriteEntry parsed = parseFavoriteEntry(entryStr);
            if (parsed == null) {
                changed = true;
                continue;
            }
            final Optional<Aetheryte> live = registry.getById(parsed.id());
            final FavoriteEntry resolved;
            if (live.isPresent()) {
                final UUID liveWorldId = live.get().worldId();
                if (!liveWorldId.equals(parsed.worldId())) {
                    changed = true;
                }
                resolved = new FavoriteEntry(parsed.id(), liveWorldId);
            } else if (parsed.worldId() != null) {
                if (registry.isWorldLoaded(parsed.worldId())) {
                    changed = true;
                    continue;
                }
                resolved = parsed;
            } else if (hasLoadedWorlds) {
                changed = true;
                continue;
            } else {
                resolved = parsed;
            }
            if (valid.putIfAbsent(resolved.id(), resolved) != null) {
                changed = true;
            }
        }
        return new LoadedFavorites(valid, changed);
    }

    private static @Nullable FavoriteEntry parseFavoriteEntry(@Nullable final String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        final int sep = raw.indexOf(':');
        if (sep < 0) {
            try {
                return new FavoriteEntry(UUID.fromString(raw), null);
            } catch (final IllegalArgumentException ignored) {
                return null;
            }
        }
        try {
            final UUID id = UUID.fromString(raw.substring(0, sep));
            final UUID worldId = UUID.fromString(raw.substring(sep + 1));
            return new FavoriteEntry(id, worldId);
        } catch (final IllegalArgumentException ignored) {
            return null;
        }
    }

    private static void writeFavorites(
            final PersistentDataContainer pdc,
            final Map<UUID, FavoriteEntry> entries
    ) {
        if (entries.isEmpty()) {
            pdc.remove(FAVORITES_KEY);
        } else {
            final List<String> serialized = entries.values().stream()
                    .map(FavoriteEntry::serialize)
                    .toList();
            pdc.set(FAVORITES_KEY, PersistentDataType.LIST.strings(), serialized);
        }
    }

    /**
     * Returns the player's persisted warp sort order, defaulting to {@link WarpSortOrder#DISTANCE} (#55).
     */
    public WarpSortOrder getWarpSortOrder(final Player player) {
        final PersistentDataContainer pdc = player.getPersistentDataContainer();
        if (pdc == null) {
            return WarpSortOrder.DISTANCE;
        }
        return WarpSortOrder.fromId(pdc.get(WARP_SORT_KEY, PersistentDataType.STRING));
    }

    /**
     * Persists the player's selected warp sort order in their PDC (#55).
     */
    public void setWarpSortOrder(final Player player, final WarpSortOrder sortOrder) {
        final PersistentDataContainer pdc = player.getPersistentDataContainer();
        if (pdc != null) {
            pdc.set(WARP_SORT_KEY, PersistentDataType.STRING, sortOrder.id());
        }
    }

    /**
     * Validates and sanitizes an Aetheryte name.
     */
    public static Optional<String> sanitizeName(final String rawName) {
        final String trimmed = rawName.strip();
        if (trimmed.isEmpty() || trimmed.length() > MAX_NAME_LENGTH) {
            return Optional.empty();
        }
        return Optional.of(trimmed);
    }

    /**
     * Checks whether the given player is permitted to place a new Aetheryte (#17).
     */
    public static boolean canPlace(final Player player) {
        return Permissions.canPlace(player);
    }

    /**
     * Checks whether the given player is permitted to use Aetheryte warps (#17).
     */
    public static boolean canUse(final Player player) {
        return Permissions.canUse(player);
    }

    /**
     * Checks whether the given player is allowed to remove the specified Aetheryte (#17).
     */
    public static boolean canRemove(final Player player, final Aetheryte aetheryte) {
        return Permissions.canRemove(player, player.getUniqueId(), aetheryte);
    }

    /**
     * Checks whether the given player is allowed to rename the specified Aetheryte (#57).
     */
    public static boolean canRename(final Player player, final Aetheryte aetheryte) {
        return Permissions.canRename(player, player.getUniqueId(), aetheryte);
    }

    /**
     * Checks whether the given player holds administrative privileges (#57).
     */
    public static boolean canAdmin(final Player player) {
        return Permissions.canAdmin(player);
    }

    /**
     * Checks whether the given player may warp to {@code aetheryte} under visibility rules & bypass permissions (#24).
     */
    public static boolean canAccessAetheryte(final Player player, final Aetheryte aetheryte) {
        return Permissions.canAccessVisibility(player, player.getUniqueId(), aetheryte);
    }

    /**
     * Checks whether the given player may warp to {@code aetheryte}, enforcing network visibility and invitees
     * when {@code aetheryte} belongs to a network (#24, #27).
     */
    public boolean canAccessDestination(final Player player, final Aetheryte aetheryte) {
        final AetheryteNetwork network = networkFor(aetheryte);
        if (network != null) {
            return Permissions.canAccessVisibility(player, player.getUniqueId(), network);
        }
        return Permissions.canAccessVisibility(player, player.getUniqueId(), aetheryte);
    }

    /**
     * Returns the {@link AetheryteNetwork} owning {@code aetheryte}, or {@code null} for standalone normal Aetherytes (#27).
     */
    public @Nullable AetheryteNetwork networkFor(final Aetheryte aetheryte) {
        return aetheryte.networkId() != null ? registry.getNetworkById(aetheryte.networkId()).orElse(null) : null;
    }

    /**
     * Returns the effective visibility for {@code aetheryte} (network visibility if inside a network) (#24, #27).
     */
    public AetheryteVisibility effectiveVisibility(final Aetheryte aetheryte) {
        final AetheryteNetwork network = networkFor(aetheryte);
        return network != null ? network.visibility() : aetheryte.visibility();
    }

    /**
     * Returns the effective invitee set for {@code aetheryte} (network invitees if inside a network) (#24, #27).
     */
    public Set<UUID> effectiveInvitees(final Aetheryte aetheryte) {
        final AetheryteNetwork network = networkFor(aetheryte);
        return network != null ? network.invitedPlayers() : aetheryte.invitedPlayers();
    }

    /**
     * Checks whether the given player may manage visibility and invitees for {@code aetheryte} (#24).
     */
    public static boolean canManageVisibility(final Player player, final Aetheryte aetheryte) {
        return Permissions.canManageVisibility(player, player.getUniqueId(), aetheryte);
    }

    /**
     * Checks whether {@code player} may manage visibility, invitees, and network settings for {@code aetheryte}
     * (requiring network ownership or admin for network Aetherytes) (#24, #27).
     */
    public boolean canManageVisibilityOrNetwork(final Player player, final Aetheryte aetheryte) {
        final AetheryteNetwork network = networkFor(aetheryte);
        if (network != null) {
            return Permissions.canManageNetwork(player, player.getUniqueId(), network);
        }
        return Permissions.canManageVisibility(player, player.getUniqueId(), aetheryte);
    }

    /**
     * Checks whether warping from {@code source} to {@code destination} is allowed by their network/type routing (#27).
     */
    public boolean isNetworkRoutable(final @Nullable Aetheryte source, final Aetheryte destination) {
        if (source == null) {
            return true;
        }
        return WarpDestinationQuery.canRouteBetweenAetherytes(
                source,
                destination,
                id -> registry.getNetworkById(id).orElse(null)
        );
    }

    /**
     * Plays the configured error sound to {@code player} using {@code variation}'s overrides (#77).
     */
    public void playErrorSound(final Player player, final String variation) {
        soundService.playError(player, variation);
    }

    /**
     * Resolves the {@link AetheryteVariation} configured for {@code aetheryte}, falling back to default.
     */
    public AetheryteVariation variationFor(final Aetheryte aetheryte) {
        return variationRegistry.getOrDefault(aetheryte.variation());
    }

    /**
     * Resolves the effective placement cost entry list for {@code variation} at {@code visibility} (#25).
     *
     * <p>Non-null visibility overrides (including {@code []}) replace the base placement cost list; {@code null}
     * falls back to the base placement cost list.
     */
    public List<CostEntry> resolvePlacementCostEntries(
            final AetheryteVariation variation,
            final AetheryteVisibility visibility
    ) {
        final List<CostEntry> override = variation.placement().visibilityCost().costFor(visibility);
        return override != null ? override : variation.placement().cost();
    }

    /**
     * Returns the additional network create/join cost entries for {@code variation} (#27).
     */
    public List<CostEntry> resolveNetworkExtraCostEntries(
            final AetheryteVariation variation,
            final boolean createNewNetwork
    ) {
        if (!variation.isNetwork()) {
            return List.of();
        }
        return createNewNetwork ? variation.network().cost().create() : variation.network().cost().join();
    }

    /**
     * Computes the effective placement {@link CostQuote} for {@code player} and {@code visibility} (#25).
     */
    public CostQuote computePlacementCostQuote(
            final Player player,
            final UUID ownerId,
            final String variationId,
            final AetheryteVisibility visibility,
            final EconomyProvider economy
    ) {
        final String normalizedVar = Aetheryte.normalizeVariation(variationId);
        final AetheryteVariation variation = variationRegistry.getOrDefault(normalizedVar);
        final CostBundle bundle = new CostBundle(resolvePlacementCostEntries(variation, visibility));
        if (bundle.isEmpty()) {
            return CostQuote.FREE;
        }
        final Map<String, Double> costVars = Map.of(
                "owned_count", (double) registry.countByOwner(ownerId),
                "variation_count", (double) registry.countByOwnerAndVariation(ownerId, normalizedVar)
        );
        return bundle.quote(player, costVars, economy);
    }

    /**
     * Computes the combined placement + network create/join {@link CostQuote} for placing an Aetheryte (#25, #27).
     *
     * @param createNewNetwork {@code true} if creating a new network, {@code false} if joining an existing network,
     *                         or {@code null} if not a network variation
     */
    public CostQuote computeTotalPlacementCostQuote(
            final Player player,
            final UUID ownerId,
            final String variationId,
            final AetheryteVisibility visibility,
            final @Nullable Boolean createNewNetwork,
            final EconomyProvider economy
    ) {
        final String normalizedVar = Aetheryte.normalizeVariation(variationId);
        final AetheryteVariation variation = variationRegistry.getOrDefault(normalizedVar);
        final List<CostEntry> placementEntries = resolvePlacementCostEntries(variation, visibility);
        final List<CostEntry> extraEntries = (variation.isNetwork() && createNewNetwork != null)
                ? resolveNetworkExtraCostEntries(variation, createNewNetwork)
                : List.of();
        final List<CostEntry> combined = new ArrayList<>(placementEntries.size() + extraEntries.size());
        combined.addAll(placementEntries);
        combined.addAll(extraEntries);
        final CostBundle bundle = new CostBundle(combined);
        if (bundle.isEmpty()) {
            return CostQuote.FREE;
        }
        final Map<String, Double> costVars = Map.of(
                "owned_count", (double) registry.countByOwner(ownerId),
                "variation_count", (double) registry.countByOwnerAndVariation(ownerId, normalizedVar)
        );
        return bundle.quote(player, costVars, economy);
    }

    /**
     * Checks whether the player has already reached the global or variation-specific placement limit (#43).
     *
     * @return an error {@link Component} if a limit is reached, or {@link Optional#empty()} if allowed
     */
    public Optional<Component> checkPlacementLimit(final Player player, final String variationId) {
        if (Permissions.canBypassLimit(player)) {
            return Optional.empty();
        }
        final UUID ownerId = player.getUniqueId();
        final String normalizedVar = Aetheryte.normalizeVariation(variationId);
        final AetheryteVariation variation = variationRegistry.getOrDefault(normalizedVar);

        final int maxGlobal = globalMaxPerPlayerSupplier.getAsInt();
        if (maxGlobal >= 0 && registry.countByOwner(ownerId) >= maxGlobal) {
            return Optional.of(messages.errorLimitReachedGlobal(player, maxGlobal));
        }

        final int maxVariation = variation.limit().maxPerPlayer();
        if (maxVariation >= 0 && registry.countByOwnerAndVariation(ownerId, normalizedVar) >= maxVariation) {
            return Optional.of(messages.errorLimitReachedVariation(player, variation.displayName(), maxVariation));
        }

        return Optional.empty();
    }

    /**
     * Returns the effective placement cooldown in ticks for the given variation, using the variation override
     * when {@code >= 0} or falling back to the global {@code limits.placement-cooldown-ticks} (#43).
     */
    public int effectiveCooldownTicks(final String variationId) {
        final AetheryteVariation variation = variationRegistry.getOrDefault(Aetheryte.normalizeVariation(variationId));
        final int variationCooldown = variation.limit().cooldownTicks();
        if (variationCooldown >= 0) {
            return variationCooldown;
        }
        return Math.max(0, globalCooldownTicksSupplier.getAsInt());
    }

    /**
     * Calculates the remaining placement cooldown in ticks for {@code player} based on the last placement tick
     * stored in the player's {@link PersistentDataContainer} (#43).
     *
     * @return remaining cooldown ticks ({@code > 0} if still on cooldown, {@code 0} if ready or bypassed)
     */
    public int getRemainingCooldownTicks(final Player player, final String variationId) {
        if (Permissions.canBypassLimit(player)) {
            return 0;
        }
        return getRawRemainingCooldownTicks(player, variationId);
    }

    private int getRawRemainingCooldownTicks(final Player player, final String variationId) {
        final int cooldownTicks = effectiveCooldownTicks(variationId);
        if (cooldownTicks <= 0) {
            return 0;
        }
        final PersistentDataContainer pdc = player.getPersistentDataContainer();
        if (pdc == null) {
            return 0;
        }
        final Long lastPlaceTick = pdc.get(LAST_PLACE_TICK_KEY, PersistentDataType.LONG);
        if (lastPlaceTick == null) {
            return 0;
        }
        final long currentTick = tickSupplier.applyAsLong(player);
        final long elapsed = currentTick - lastPlaceTick;
        if (elapsed < 0L || elapsed >= cooldownTicks) {
            return 0;
        }
        return (int) (cooldownTicks - elapsed);
    }

    /**
     * Collects localized reasons for any non-cost placement restrictions currently bypassed for {@code player} (#69).
     */
    public List<Component> collectPlacementBypassReasons(
            final Player player,
            final World world,
            final int blockX,
            final int blockY,
            final int blockZ,
            final String variationId
    ) {
        final String normalizedVar = Aetheryte.normalizeVariation(variationId);
        final AetheryteVariation variation = variationRegistry.getOrDefault(normalizedVar);
        final List<Component> reasons = new ArrayList<>();
        appendDimensionPlaceBypassReason(player, world, reasons);
        appendLimitAndDistanceBypassReasons(
                player,
                world,
                blockX,
                blockY,
                blockZ,
                normalizedVar,
                variation,
                Permissions.canBypassLimit(player),
                Permissions.canBypassPlacementDistance(player),
                reasons
        );
        appendCooldownBypassReason(player, normalizedVar, Permissions.canBypassLimit(player), reasons);
        return reasons;
    }

    private void appendDimensionPlaceBypassReason(
            final Player player,
            final World world,
            final List<Component> reasons
    ) {
        final String worldName = world.getName();
        if (Permissions.canBypassDimension(player) && !dimensionConfig().isPlaceAllowed(worldName)) {
            reasons.add(messages.bypassReasonDimensionPlace(player, resolveDimensionDisplayComponent(worldName)));
        }
    }

    private void appendLimitAndDistanceBypassReasons(
            final Player player,
            final World world,
            final int blockX,
            final int blockY,
            final int blockZ,
            final String normalizedVar,
            final AetheryteVariation variation,
            final boolean bypassLimit,
            final boolean canBypassDistance,
            final List<Component> reasons
    ) {
        final UUID ownerId = player.getUniqueId();
        if (bypassLimit && ownerId != null) {
            final int maxGlobal = globalMaxPerPlayerSupplier.getAsInt();
            if (maxGlobal >= 0 && registry.countByOwner(ownerId) >= maxGlobal) {
                reasons.add(messages.bypassReasonLimitGlobal(player, maxGlobal));
            }
            final int maxVariation = variation.limit().maxPerPlayer();
            if (maxVariation >= 0 && registry.countByOwnerAndVariation(ownerId, normalizedVar) >= maxVariation) {
                reasons.add(messages.bypassReasonLimitVariation(player, variation.displayName(), maxVariation));
            }
        }
        if (canBypassDistance) {
            final double minDistance = effectiveMinDistance(normalizedVar);
            if (minDistance > 0.0 && registry.findWithinDistance(world.getUID(), blockX, blockY, blockZ, minDistance).isPresent()) {
                reasons.add(messages.bypassReasonPlacementDistance(player, minDistance));
            }
        }
    }

    private void appendCooldownBypassReason(
            final Player player,
            final String normalizedVar,
            final boolean bypassLimit,
            final List<Component> reasons
    ) {
        if (!bypassLimit) {
            return;
        }
        final int remainingTicks = getRawRemainingCooldownTicks(player, normalizedVar);
        if (remainingTicks > 0) {
            reasons.add(messages.bypassReasonPlacementCooldown(player, remainingTicks));
        }
    }

    /**
     * Checks whether the player is currently on placement cooldown, re-syncing the client-side item cooldown
     * overlay packet if still on cooldown (#43).
     *
     * @return a localized error {@link Component} if on cooldown, or {@link Optional#empty()} if allowed
     */
    public Optional<Component> checkPlacementCooldown(final Player player, final String variationId) {
        final int remainingTicks = getRemainingCooldownTicks(player, variationId);
        if (remainingTicks <= 0) {
            return Optional.empty();
        }
        cooldownPacketSender.sendCooldown(player, remainingTicks);
        return Optional.of(messages.errorPlacementCooldown(player, remainingTicks));
    }

    /**
     * Records the current tick in the player's {@link PersistentDataContainer} and sends the client-side
     * cooldown packet via PacketEvents when an Aetheryte is placed (#43).
     */
    public void recordPlacementCooldown(final Player player, final String variationId) {
        if (Permissions.canBypassLimit(player)) {
            return;
        }
        final int cooldownTicks = effectiveCooldownTicks(variationId);
        if (cooldownTicks <= 0) {
            return;
        }
        final long currentTick = tickSupplier.applyAsLong(player);
        final PersistentDataContainer pdc = player.getPersistentDataContainer();
        if (pdc != null) {
            pdc.set(LAST_PLACE_TICK_KEY, PersistentDataType.LONG, currentTick);
        }
        cooldownPacketSender.sendCooldown(player, cooldownTicks);
    }

    /**
     * Evaluates whether a player can warp from {@code source} to {@code destination}, checking both permissions
     * and the configured {@link WarpCostEvaluator} (#12, #13, #17).
     */
    public WarpEvaluation evaluateWarp(
            final Player player,
            final @Nullable Aetheryte source,
            final Aetheryte destination
    ) {
        final WarpEvaluation raw = costEvaluator.evaluate(player, source, destination);
        return evaluateWarpWithRaw(player, source, destination, raw);
    }

    private WarpEvaluation evaluateWarpWithRaw(
            final Player player,
            final @Nullable Aetheryte source,
            final Aetheryte destination,
            final WarpEvaluation raw
    ) {
        final @Nullable String sourceWorldName = resolveSourceWorldName(player, source);
        final @Nullable Component sourceDisableError = resolveDisabledDimensionError(player, sourceWorldName);
        final WarpEvaluation checked = applyVisibilityAndNetworkCheck(
                player,
                source,
                destination,
                applyDimensionUseCheck(
                        player,
                        sourceDisableError,
                        destination,
                        new LinkedHashMap<>(2),
                        raw
                )
        );
        final boolean hasUsePerm = canUse(player);
        final boolean canBypass = hasUsePerm && Permissions.canBypassWarpCost(player);
        final @Nullable String plainFree = canBypass
                ? PlainTextComponentSerializer.plainText().serialize(messages.freeCostLabel(player))
                : null;
        return applyPermissionAndBypass(player, checked, hasUsePerm, canBypass, null, plainFree);
    }

    /**
     * Batch-evaluates warping from {@code source} to all {@code destinations} in order (#20).
     */
    public List<WarpEvaluation> evaluateWarps(
            final Player player,
            final @Nullable Aetheryte source,
            final List<Aetheryte> destinations
    ) {
        if (destinations.isEmpty()) {
            return List.of();
        }
        final List<WarpEvaluation> raw = costEvaluator.evaluateBatch(player, source, destinations);
        final DimensionRoutesConfig dimensions = dimensionConfig();
        final boolean bypassDimension = Permissions.canBypassDimension(player);
        final UUID playerId = player.getUniqueId();
        final boolean bypassVisibility = Permissions.canBypassVisibility(player);
        final @Nullable String sourceWorldName = resolveSourceWorldName(player, source);
        final @Nullable Component sourceDisableError = (sourceWorldName != null
                && !bypassDimension
                && !dimensions.isUseAllowed(sourceWorldName))
                ? messages.errorDimensionUseDisabled(player, resolveDimensionDisplayComponent(sourceWorldName))
                : null;
        final Map<UUID, String> worldNameCache = new LinkedHashMap<>();
        final Map<String, Component> destDisableErrorCache = new LinkedHashMap<>();
        final boolean hasUsePerm = canUse(player);
        final @Nullable Component noPermMsg = hasUsePerm ? null : messages.get(player, MessageKey.ERROR_NO_WARP_PERMISSION);
        final boolean canBypass = hasUsePerm && Permissions.canBypassWarpCost(player);
        final @Nullable String plainFree = canBypass ? messages.freeCostPlain(player) : null;
        @Nullable Component visibilityDeniedMsg = null;
        @Nullable Component networkMismatchMsg = null;

        final List<WarpEvaluation> results = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            final Aetheryte dest = destinations.get(i);
            WarpEvaluation checked = raw.get(i);
            if (checked.denyReasonCode() != WarpEvaluation.DenyReason.DIMENSION_DISABLED) {
                if (sourceDisableError != null) {
                    checked = WarpEvaluation.denied(
                            checked.costDisplay(),
                            sourceDisableError,
                            WarpEvaluation.DenyReason.DIMENSION_DISABLED
                    );
                } else if (!bypassDimension) {
                    final String destWorldName = worldNameCache.computeIfAbsent(
                            dest.worldId(),
                            id -> resolveWorldName(id, dest.worldName())
                    );
                    if (!dimensions.isUseAllowed(destWorldName)) {
                        final Component err = destDisableErrorCache.computeIfAbsent(
                                destWorldName,
                                name -> messages.errorDimensionUseDisabled(player, resolveDimensionDisplayComponent(name))
                        );
                        checked = WarpEvaluation.denied(
                                checked.costDisplay(),
                                err,
                                WarpEvaluation.DenyReason.DIMENSION_DISABLED
                        );
                    }
                }
            }
            final WarpEvaluation.DenyReason existing = checked.denyReasonCode();
            if (existing != WarpEvaluation.DenyReason.DIMENSION_DISABLED
                    && existing != WarpEvaluation.DenyReason.NOT_FOUND
                    && existing != WarpEvaluation.DenyReason.VISIBILITY_DENIED
                    && existing != WarpEvaluation.DenyReason.NETWORK_MISMATCH) {
                if (!canAccessDestination(playerId, bypassVisibility, dest)) {
                    if (visibilityDeniedMsg == null) {
                        visibilityDeniedMsg = messages.get(player, MessageKey.ERROR_VISIBILITY_DENIED);
                    }
                    checked = WarpEvaluation.denied(
                            checked.costDisplay(),
                            visibilityDeniedMsg,
                            WarpEvaluation.DenyReason.VISIBILITY_DENIED
                    );
                } else if (!isNetworkRoutable(source, dest)) {
                    if (networkMismatchMsg == null) {
                        networkMismatchMsg = messages.get(player, MessageKey.ERROR_NETWORK_MISMATCH);
                    }
                    checked = WarpEvaluation.denied(
                            checked.costDisplay(),
                            networkMismatchMsg,
                            WarpEvaluation.DenyReason.NETWORK_MISMATCH
                    );
                }
            }
            results.add(applyPermissionAndBypass(player, checked, hasUsePerm, canBypass, noPermMsg, plainFree));
        }
        return results;
    }

    private boolean canAccessDestination(final UUID playerId, final boolean bypassVisibility, final Aetheryte aetheryte) {
        final AetheryteNetwork network = networkFor(aetheryte);
        if (network != null) {
            return network.isAccessibleTo(playerId, bypassVisibility);
        }
        return aetheryte.isAccessibleTo(playerId) || bypassVisibility;
    }

    private WarpEvaluation applyVisibilityAndNetworkCheck(
            final Player player,
            final @Nullable Aetheryte source,
            final Aetheryte destination,
            final WarpEvaluation evaluation
    ) {
        final WarpEvaluation.DenyReason existing = evaluation.denyReasonCode();
        if (existing == WarpEvaluation.DenyReason.DIMENSION_DISABLED
                || existing == WarpEvaluation.DenyReason.NOT_FOUND
                || existing == WarpEvaluation.DenyReason.VISIBILITY_DENIED
                || existing == WarpEvaluation.DenyReason.NETWORK_MISMATCH) {
            return evaluation;
        }
        if (!canAccessDestination(player, destination)) {
            return WarpEvaluation.denied(
                    evaluation.costDisplay(),
                    messages.get(player, MessageKey.ERROR_VISIBILITY_DENIED),
                    WarpEvaluation.DenyReason.VISIBILITY_DENIED
            );
        }
        if (!isNetworkRoutable(source, destination)) {
            return WarpEvaluation.denied(
                    evaluation.costDisplay(),
                    messages.get(player, MessageKey.ERROR_NETWORK_MISMATCH),
                    WarpEvaluation.DenyReason.NETWORK_MISMATCH
            );
        }
        return evaluation;
    }

    private static @Nullable String resolveSourceWorldName(final Player player, final @Nullable Aetheryte source) {
        if (source != null) {
            return resolveWorldName(source.worldId(), source.worldName());
        }
        final World playerWorld = player.getWorld();
        return playerWorld != null ? playerWorld.getName() : null;
    }

    private @Nullable Component resolveDisabledDimensionError(
            final Player player,
            final @Nullable String worldName
    ) {
        if (worldName == null || isDimensionUseAllowed(player, worldName)) {
            return null;
        }
        return messages.errorDimensionUseDisabled(player, resolveDimensionDisplayComponent(worldName));
    }

    private WarpEvaluation applyDimensionUseCheck(
            final Player player,
            final @Nullable Component sourceDisableError,
            final Aetheryte destination,
            final Map<String, Component> destDisableErrorCache,
            final WarpEvaluation evaluation
    ) {
        if (evaluation.denyReasonCode() == WarpEvaluation.DenyReason.DIMENSION_DISABLED) {
            return evaluation;
        }
        if (sourceDisableError != null) {
            return WarpEvaluation.denied(
                    evaluation.costDisplay(),
                    sourceDisableError,
                    WarpEvaluation.DenyReason.DIMENSION_DISABLED
            );
        }
        final String destWorldName = resolveWorldName(destination.worldId(), destination.worldName());
        if (!isDimensionUseAllowed(player, destWorldName)) {
            final Component err = destDisableErrorCache.computeIfAbsent(
                    destWorldName,
                    name -> messages.errorDimensionUseDisabled(player, resolveDimensionDisplayComponent(name))
            );
            return WarpEvaluation.denied(
                    evaluation.costDisplay(),
                    err,
                    WarpEvaluation.DenyReason.DIMENSION_DISABLED
            );
        }
        return evaluation;
    }

    private WarpEvaluation applyPermissionAndBypass(
            final Player player,
            final WarpEvaluation evaluation,
            final boolean hasUsePermission,
            final boolean canBypass,
            final @Nullable Component cachedNoPermissionMsg,
            final @Nullable String cachedPlainFree
    ) {
        if (!hasUsePermission) {
            final Component noPerm = cachedNoPermissionMsg != null
                    ? cachedNoPermissionMsg
                    : messages.get(player, MessageKey.ERROR_NO_WARP_PERMISSION);
            return WarpEvaluation.denied(
                    evaluation.costDisplay(),
                    noPerm,
                    WarpEvaluation.DenyReason.NO_PERMISSION
            );
        }
        if (canBypass) {
            final Component originalCost = evaluation.costDisplay();
            final Component bypassedCostDisplay = isNonFreeCost(player, originalCost, cachedPlainFree)
                    ? messages.get(player, MessageKey.COST_BYPASSED, Placeholder.component("cost", originalCost))
                    : originalCost;

            if (evaluation.denyReasonCode() == WarpEvaluation.DenyReason.INSUFFICIENT_COST) {
                return WarpEvaluation.permitted(bypassedCostDisplay);
            }
            if (evaluation.allowed()) {
                return WarpEvaluation.permitted(bypassedCostDisplay);
            }
            return new WarpEvaluation(false, bypassedCostDisplay, evaluation.denyReason(), evaluation.denyReasonCode());
        }
        return evaluation;
    }

    private boolean hasValidHub(final AetheryteNetwork network, final UUID worldId) {
        final @Nullable UUID hubId = network.hubAetheryteId();
        if (hubId == null) {
            return false;
        }
        return registry.getById(hubId)
                .filter(hub -> hub.worldId().equals(worldId) && hub.networkId() == null)
                .isPresent();
    }

    /**
     * Lists existing Hub-backed Aetheryte networks in {@code worldId} that {@code player} is allowed to join (#27).
     */
    public List<AetheryteNetwork> listJoinableNetworks(final Player player, final UUID worldId) {
        final UUID playerId = player.getUniqueId();
        final boolean admin = Permissions.canAdmin(player);
        return registry.getNetworksByWorld(worldId).stream()
                .filter(net -> hasValidHub(net, worldId) && net.canJoin(playerId, admin))
                .sorted(java.util.Comparator
                        .comparing((AetheryteNetwork net) -> !net.ownerId().equals(playerId))
                        .thenComparing(AetheryteNetwork::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    /**
     * Places a new Aetheryte of the {@code default} variation with {@link AetheryteVisibility#PUBLIC} (#6, #11, #12).
     */
    public void placeAetheryte(
            final Player player,
            final World world,
            final int blockX,
            final int blockY,
            final int blockZ,
            final String rawName
    ) {
        placeAetheryte(player, world, blockX, blockY, blockZ, rawName, Aetheryte.DEFAULT_VARIATION);
    }

    /**
     * Places a new Aetheryte of the specified variation with {@link AetheryteVisibility#PUBLIC} (#6, #11, #12).
     */
    public void placeAetheryte(
            final Player player,
            final World world,
            final int blockX,
            final int blockY,
            final int blockZ,
            final String rawName,
            final String variationId
    ) {
        placeAetheryte(player, world, blockX, blockY, blockZ, rawName, variationId, AetheryteVisibility.PUBLIC);
    }

    /**
     * Places a new Aetheryte of the specified variation and initial visibility (#24, #25).
     */
    public void placeAetheryte(
            final Player player,
            final World world,
            final int blockX,
            final int blockY,
            final int blockZ,
            final String rawName,
            final String variationId,
            final AetheryteVisibility initialVisibility
    ) {
        placeAetheryteInNetwork(player, world, blockX, blockY, blockZ, rawName, variationId, initialVisibility, null, null);
    }

    /**
     * Places a new Aetheryte of the specified variation, initial visibility, and optional network creation/join target
     * backed by a non-ticking {@link Marker} entity using Folia's EntityScheduler and RegionScheduler (#6, #11, #12,
     * #24, #25, #27, #37, #42, #43).
     */
    public void placeAetheryteInNetwork(
            final Player player,
            final World world,
            final int blockX,
            final int blockY,
            final int blockZ,
            final String rawName,
            final String variationId,
            final AetheryteVisibility initialVisibility,
            final @Nullable UUID joinNetworkId,
            final @Nullable String newNetworkName
    ) {
        if (!canPlace(player)) {
            messages.send(player, MessageKey.ERROR_NO_PERMISSION);
            return;
        }
        final Optional<Component> dimensionPlaceError = checkPlacementDimension(player, world);
        if (dimensionPlaceError.isPresent()) {
            player.sendMessage(dimensionPlaceError.get());
            return;
        }
        final Optional<String> validName = sanitizeName(rawName);
        if (validName.isEmpty()) {
            messages.send(player, MessageKey.ERROR_INVALID_NAME);
            return;
        }
        final String name = validName.get();
        final String normalizedVar = Aetheryte.normalizeVariation(variationId);
        final AetheryteVariation variation = variationRegistry.getOrDefault(normalizedVar);

        if (registry.getByPosition(world, blockX, blockY, blockZ).isPresent()) {
            messages.send(player, MessageKey.ERROR_ALREADY_EXISTS);
            return;
        }

        final Optional<Component> preLimitError = checkPlacementLimit(player, normalizedVar);
        if (preLimitError.isPresent()) {
            player.sendMessage(preLimitError.get());
            return;
        }

        final UUID ownerId = player.getUniqueId();
        final boolean bypassLimit = Permissions.canBypassLimit(player);
        final boolean canBypassDistance = Permissions.canBypassPlacementDistance(player);
        final boolean networkVariation = variation.isNetwork();

        final AetheryteVisibility requestedVisibility =
                initialVisibility != null ? initialVisibility : AetheryteVisibility.PUBLIC;
        final AetheryteVisibility effectiveVisibility;

        final int effectiveMaxGlobalNetworks = bypassLimit ? -1 : maxNetworksPerPlayerSupplier.getAsInt();
        final int effectiveMaxVariationNetworks = bypassLimit ? -1 : variation.network().limit().maxPerPlayerOrDefault();
        final int effectiveMaxNetworkAetherytes = bypassLimit ? -1 : variation.network().limit().maxAetheryteOrDefault();
        final double effectiveMaxNetworkDistance = canBypassDistance ? -1.0 : variation.network().limit().maxDistanceOrDefault();

        if (networkVariation) {
            if (joinNetworkId == null) {
                final MessageKey errKey = listJoinableNetworks(player, world.getUID()).isEmpty()
                        ? MessageKey.ERROR_NO_JOINABLE_NETWORKS
                        : MessageKey.ERROR_NETWORK_HUB_REQUIRED;
                messages.send(player, errKey);
                soundService.playError(player, normalizedVar);
                return;
            }
            final AetheryteNetwork existingNet = registry.getNetworkById(joinNetworkId).orElse(null);
            if (existingNet == null || !existingNet.worldId().equals(world.getUID())) {
                messages.send(player, MessageKey.ERROR_NETWORK_NOT_FOUND);
                soundService.playError(player, normalizedVar);
                return;
            }
            if (!hasValidHub(existingNet, world.getUID())) {
                messages.send(player, MessageKey.ERROR_NETWORK_HUB_REQUIRED);
                soundService.playError(player, normalizedVar);
                return;
            }
            if (!existingNet.canJoin(ownerId, Permissions.canAdmin(player))) {
                messages.send(player, MessageKey.ERROR_NETWORK_NOT_JOINABLE);
                soundService.playError(player, normalizedVar);
                return;
            }
            if (effectiveMaxNetworkAetherytes >= 0 && registry.countAetherytesInNetwork(joinNetworkId) >= effectiveMaxNetworkAetherytes) {
                player.sendMessage(messages.errorNetworkAetheryteLimit(player, effectiveMaxNetworkAetherytes));
                soundService.playError(player, normalizedVar);
                return;
            }
            if (effectiveMaxNetworkDistance > 0.0
                    && !registry.isWithinNetworkDistance(joinNetworkId, world.getUID(), blockX, blockY, blockZ, effectiveMaxNetworkDistance)) {
                player.sendMessage(messages.errorNetworkTooFar(player, effectiveMaxNetworkDistance));
                soundService.playError(player, normalizedVar);
                return;
            }
            effectiveVisibility = existingNet.visibility();
        } else {
            effectiveVisibility = requestedVisibility;
        }

        final Location targetLocation = new Location(world, blockX, blockY, blockZ);
        final List<Component> initialBypassReasons = new ArrayList<>();
        appendDimensionPlaceBypassReason(player, world, initialBypassReasons);

        // Step 1: Check cooldown and consume the Aetheryte item of the matching variation on the player's entity thread.
        player.getScheduler().run(plugin, task -> {
            if (!bypassLimit && !pendingPlacements.add(ownerId)) {
                final int remaining = Math.max(1, getRemainingCooldownTicks(player, normalizedVar));
                cooldownPacketSender.sendCooldown(player, remaining);
                player.sendMessage(messages.errorPlacementCooldown(player, remaining));
                return;
            }

            appendCooldownBypassReason(player, normalizedVar, bypassLimit, initialBypassReasons);
            final Optional<Component> cooldownError = checkPlacementCooldown(player, normalizedVar);
            if (cooldownError.isPresent()) {
                pendingPlacements.remove(ownerId);
                player.sendMessage(cooldownError.get());
                return;
            }

            final Optional<Component> distanceError = checkPlacementDistance(player, world, blockX, blockY, blockZ, normalizedVar);
            if (distanceError.isPresent()) {
                pendingPlacements.remove(ownerId);
                player.sendMessage(distanceError.get());
                return;
            }

            final boolean creative = player.getGameMode() == GameMode.CREATIVE;
            final boolean bypassCost = Permissions.canBypassPlaceCost(player);
            final List<CostEntry> basePlacementEntries = resolvePlacementCostEntries(variation, effectiveVisibility);
            final List<CostEntry> networkExtraEntries = networkVariation
                    ? resolveNetworkExtraCostEntries(variation, false)
                    : List.of();
            final List<CostEntry> combinedPlacementEntries = new ArrayList<>(basePlacementEntries.size() + networkExtraEntries.size());
            combinedPlacementEntries.addAll(basePlacementEntries);
            combinedPlacementEntries.addAll(networkExtraEntries);
            final CostBundle placementCostBundle = new CostBundle(combinedPlacementEntries);
            final CostQuote placementQuote;
            final EconomyProvider activeEconomy = this.economyProvider;
            if (!creative && !placementCostBundle.isEmpty()) {
                final Map<String, Double> costVars = Map.of(
                        "owned_count", (double) registry.countByOwner(ownerId),
                        "variation_count", (double) registry.countByOwnerAndVariation(ownerId, normalizedVar)
                );
                final CostQuote quoted = placementCostBundle.quote(player, costVars, activeEconomy);
                if (bypassCost) {
                    if (!quoted.isFree()) {
                        final Component costDisplay = CostFormatter.format(player, quoted, activeEconomy, messages, true);
                        initialBypassReasons.add(messages.bypassReasonCostPlace(player, costDisplay));
                    }
                    placementQuote = CostQuote.FREE;
                } else {
                    placementQuote = quoted;
                    if (!placementQuote.affordable()) {
                        pendingPlacements.remove(ownerId);
                        final Component reason = CostFormatter.formatMissingRequirements(player, placementQuote, activeEconomy, messages);
                        player.sendMessage(messages.get(player, MessageKey.ERROR_PLACEMENT_COST_INSUFFICIENT, Placeholder.component("reason", reason)));
                        return;
                    }
                }
            } else {
                placementQuote = CostQuote.FREE;
            }

            if (!creative && !consumeOneAetheryteItem(player.getInventory(), normalizedVar)) {
                pendingPlacements.remove(ownerId);
                messages.send(player, MessageKey.ERROR_MISSING_ITEM);
                return;
            }

            final CostQuote chargedPlacementQuote;
            if (!creative && !bypassCost && !placementCostBundle.isEmpty()) {
                final CostBundle.ChargeResult chargeResult = placementCostBundle.chargeWithResult(player, placementQuote, activeEconomy);
                if (!chargeResult.success()) {
                    refundItemToPlayer(player, targetLocation, normalizedVar);
                    if (!chargeResult.unrefundedItems().isEmpty()) {
                        recordPendingRefund(player.getUniqueId(), chargeResult.unrefundedItems());
                    }
                    pendingPlacements.remove(ownerId);
                    final Component reason = CostFormatter.formatMissingRequirements(player, placementQuote, activeEconomy, messages);
                    player.sendMessage(messages.get(player, MessageKey.ERROR_PLACEMENT_COST_INSUFFICIENT, Placeholder.component("reason", reason)));
                    return;
                }
                chargedPlacementQuote = chargeResult.chargedQuote();
            } else {
                chargedPlacementQuote = CostQuote.FREE;
            }

            // Step 2: Validate clearance, check limits atomically, and spawn the Marker entity on the region thread.
            final AtomicBoolean regionTaskEntered = new AtomicBoolean(false);
            try {
                Bukkit.getRegionScheduler().execute(plugin, targetLocation, () -> {
                    regionTaskEntered.set(true);
                    Aetheryte placedAetheryte = null;
                    try {
                    if (registry.getByPosition(world, blockX, blockY, blockZ).isPresent()) {
                        refundPlacement(player, targetLocation, normalizedVar, creative, bypassCost, placementCostBundle, chargedPlacementQuote, activeEconomy);
                        pendingPlacements.remove(ownerId);
                        messages.send(player, MessageKey.ERROR_ALREADY_EXISTS);
                        return;
                    }

                    if (!ClearanceChecker.hasClearance(world, blockX, blockY, blockZ, variation)) {
                        refundPlacement(player, targetLocation, normalizedVar, creative, bypassCost, placementCostBundle, chargedPlacementQuote, activeEconomy);
                        pendingPlacements.remove(ownerId);
                        sendClearanceError(player, variation);
                        soundService.playError(player, normalizedVar);
                        return;
                    }

                    final @Nullable UUID assignedNetworkId;
                    final AetheryteVisibility storedVisibility;
                    if (networkVariation && joinNetworkId != null) {
                        final AetheryteNetwork latestJoinNet = registry.getNetworkById(joinNetworkId).orElse(null);
                        if (latestJoinNet == null || !latestJoinNet.worldId().equals(world.getUID())) {
                            refundPlacement(player, targetLocation, normalizedVar, creative, bypassCost, placementCostBundle, chargedPlacementQuote, activeEconomy);
                            pendingPlacements.remove(ownerId);
                            messages.send(player, MessageKey.ERROR_NETWORK_NOT_FOUND);
                            soundService.playError(player, normalizedVar);
                            return;
                        }
                        if (!hasValidHub(latestJoinNet, world.getUID())) {
                            refundPlacement(player, targetLocation, normalizedVar, creative, bypassCost, placementCostBundle, chargedPlacementQuote, activeEconomy);
                            pendingPlacements.remove(ownerId);
                            messages.send(player, MessageKey.ERROR_NETWORK_HUB_REQUIRED);
                            soundService.playError(player, normalizedVar);
                            return;
                        }
                        if (!latestJoinNet.canJoin(ownerId, Permissions.canAdmin(player))) {
                            refundPlacement(player, targetLocation, normalizedVar, creative, bypassCost, placementCostBundle, chargedPlacementQuote, activeEconomy);
                            pendingPlacements.remove(ownerId);
                            messages.send(player, MessageKey.ERROR_NETWORK_NOT_JOINABLE);
                            soundService.playError(player, normalizedVar);
                            return;
                        }
                        assignedNetworkId = latestJoinNet.id();
                        storedVisibility = latestJoinNet.visibility();
                    } else {
                        assignedNetworkId = null;
                        storedVisibility = effectiveVisibility;
                    }

                    final Aetheryte aetheryte = new Aetheryte(
                            UUID.randomUUID(),
                            name,
                            world.getUID(),
                            world.getName(),
                            blockX,
                            blockY,
                            blockZ,
                            ownerId,
                            System.currentTimeMillis(),
                            normalizedVar,
                            player.getName(),
                            storedVisibility,
                            Set.of(),
                            assignedNetworkId
                    );

                    final List<Component> regionBypassReasons = new ArrayList<>(initialBypassReasons);
                    appendLimitAndDistanceBypassReasons(
                            player,
                            world,
                            blockX,
                            blockY,
                            blockZ,
                            normalizedVar,
                            variation,
                            bypassLimit,
                            canBypassDistance,
                            regionBypassReasons
                    );

                    final int effectiveMaxGlobal = bypassLimit ? -1 : globalMaxPerPlayerSupplier.getAsInt();
                    final int effectiveMaxVariation = bypassLimit ? -1 : variation.limit().maxPerPlayer();
                    final double effectiveMinDist = canBypassDistance ? 0.0 : effectiveMinDistance(normalizedVar);
                    final RegistrationOutcome outcome = networkVariation
                            ? registry.tryRegisterInNetwork(
                                    world,
                                    aetheryte,
                                    null,
                                    effectiveMaxGlobal,
                                    effectiveMaxVariation,
                                    effectiveMinDist,
                                    effectiveMaxGlobalNetworks,
                                    effectiveMaxVariationNetworks,
                                    effectiveMaxNetworkAetherytes,
                                    effectiveMaxNetworkDistance
                            )
                            : registry.tryRegister(
                                    world,
                                    aetheryte,
                                    effectiveMaxGlobal,
                                    effectiveMaxVariation,
                                    effectiveMinDist
                            );

                    if (outcome != RegistrationOutcome.REGISTERED) {
                        refundPlacement(player, targetLocation, normalizedVar, creative, bypassCost, placementCostBundle, chargedPlacementQuote, activeEconomy);
                        pendingPlacements.remove(ownerId);
                        switch (outcome) {
                            case ALREADY_EXISTS -> messages.send(player, MessageKey.ERROR_ALREADY_EXISTS);
                            case TOO_CLOSE -> {
                                final Component distComp = Component.text(String.format(java.util.Locale.ROOT, "%.1f", effectiveMinDist));
                                player.sendMessage(messages.get(player, MessageKey.ERROR_PLACEMENT_TOO_CLOSE, Placeholder.component("distance", distComp)));
                            }
                            case GLOBAL_LIMIT_REACHED ->
                                    player.sendMessage(messages.errorLimitReachedGlobal(player, effectiveMaxGlobal));
                            case VARIATION_LIMIT_REACHED -> player.sendMessage(
                                    messages.errorLimitReachedVariation(player, variation.displayName(), effectiveMaxVariation)
                            );
                            case NETWORK_NOT_FOUND -> messages.send(player, MessageKey.ERROR_NETWORK_NOT_FOUND);
                            case NETWORK_HUB_REQUIRED -> messages.send(player, MessageKey.ERROR_NETWORK_HUB_REQUIRED);
                            case GLOBAL_NETWORK_LIMIT_REACHED ->
                                    player.sendMessage(messages.errorNetworkLimitGlobal(player, effectiveMaxGlobalNetworks));
                            case VARIATION_NETWORK_LIMIT_REACHED -> player.sendMessage(
                                    messages.errorNetworkLimitVariation(player, variation.displayName(), effectiveMaxVariationNetworks)
                            );
                            case NETWORK_AETHERYTE_LIMIT_REACHED ->
                                    player.sendMessage(messages.errorNetworkAetheryteLimit(player, effectiveMaxNetworkAetherytes));
                            case NETWORK_TOO_FAR ->
                                    player.sendMessage(messages.errorNetworkTooFar(player, effectiveMaxNetworkDistance));
                            default -> {
                            }
                        }
                        soundService.playError(player, normalizedVar);
                        return;
                    }

                    placedAetheryte = aetheryte;

                    final Block originBlock = world.getBlockAt(blockX, blockY, blockZ);
                    if (!AetheryteVariation.isAirMaterial(originBlock.getType())) {
                        originBlock.setType(Material.AIR, true);
                    }

                    spawnOrUpdateMarkerEntity(world, aetheryte);
                    modelService.registerAetheryte(aetheryte, variation, world);
                    try {
                        hologramService.showAetheryte(aetheryte);
                    } catch (final Exception e) {
                        plugin.getSLF4JLogger().warn("Failed to display hologram for newly placed Aetheryte {}", aetheryte.id(), e);
                    }

                    soundService.playAtLocation(
                            aetheryte.markerLocation(world),
                            SoundEventType.PLACE,
                            aetheryte.variation()
                    );
                    final ScheduledTask postPlaceScheduled = player.getScheduler().run(plugin, postPlaceTask -> {
                        try {
                            recordPlacementCooldown(player, normalizedVar);
                            player.sendMessage(messages.aetheryteCreated(player, aetheryte));
                            if (!chargedPlacementQuote.isFree()) {
                                final Component paidDisplay = CostFormatter.format(player, chargedPlacementQuote, activeEconomy, messages, true);
                                player.sendMessage(messages.get(player, MessageKey.AETHERYTE_COST_PAID, Placeholder.component("cost", paidDisplay)));
                            }
                            if (!regionBypassReasons.isEmpty()) {
                                player.sendMessage(messages.bypassNotice(player, regionBypassReasons));
                            }
                        } finally {
                            pendingPlacements.remove(ownerId);
                        }
                    }, () -> pendingPlacements.remove(ownerId));
                    if (postPlaceScheduled == null) {
                        pendingPlacements.remove(ownerId);
                    }
                } catch (final Throwable t) {
                    try {
                        if (placedAetheryte != null) {
                            final Aetheryte rollbackTarget = placedAetheryte;
                            runRollbackCleanup("unregister", rollbackTarget.id(), () -> registry.unregister(world, rollbackTarget.id()));
                            runRollbackCleanup("removeMarkerEntitiesAt", rollbackTarget.id(), () -> removeMarkerEntitiesAt(world, rollbackTarget));
                            runRollbackCleanup("unregisterModel", rollbackTarget.id(), () -> modelService.unregisterAetheryte(rollbackTarget.id()));
                            runRollbackCleanup("hideHologram", rollbackTarget.id(), () -> hologramService.hideAetheryte(rollbackTarget.id()));
                        }
                        try {
                            refundPlacement(player, targetLocation, normalizedVar, creative, bypassCost, placementCostBundle, chargedPlacementQuote, activeEconomy);
                        } catch (final Throwable refundEx) {
                            plugin.getSLF4JLogger().error("Failed to refund placement cost during rollback for player {}", player.getName(), refundEx);
                        }
                    } finally {
                        pendingPlacements.remove(ownerId);
                    }
                    throw t;
                }
                });
            } catch (final Throwable t) {
                if (!regionTaskEntered.get()) {
                    try {
                        refundPlacement(player, targetLocation, normalizedVar, creative, bypassCost, placementCostBundle, chargedPlacementQuote, activeEconomy);
                    } finally {
                        pendingPlacements.remove(ownerId);
                    }
                }
                throw t;
            }
        }, null);
    }

    private void runRollbackCleanup(final String step, final UUID aetheryteId, final Runnable action) {
        try {
            action.run();
        } catch (final Throwable cleanupEx) {
            plugin.getSLF4JLogger().warn("Rollback cleanup '{}' failed for Aetheryte {}", step, aetheryteId, cleanupEx);
        }
    }

    void refundPlacement(
            final Player player,
            final Location targetLocation,
            final String normalizedVar,
            final boolean creative,
            final boolean bypassCost,
            final CostBundle costBundle,
            final CostQuote costQuote
    ) {
        refundPlacement(player, targetLocation, normalizedVar, creative, bypassCost, costBundle, costQuote, this.economyProvider);
    }

    void refundPlacement(
            final Player player,
            final Location targetLocation,
            final String normalizedVar,
            final boolean creative,
            final boolean bypassCost,
            final CostBundle costBundle,
            final CostQuote costQuote,
            final EconomyProvider paymentProvider
    ) {
        if (!creative) {
            refundItemToPlayer(player, targetLocation, normalizedVar);
            if (!bypassCost && !costBundle.isEmpty()) {
                final ScheduledTask scheduled = player.getScheduler().run(
                        plugin,
                        t -> {
                            final CostBundle.RefundResult result = costBundle.refundWithResult(player, costQuote, paymentProvider);
                            if (!result.success()) {
                                recordPendingRefund(player.getUniqueId(), result.unrefundedItems());
                                plugin.getSLF4JLogger().warn(
                                        "Placement refund failed for player {}. Queued for next login.",
                                        player.getUniqueId());
                            }
                        },
                        () -> {
                            recordPendingRefund(player.getUniqueId(), costQuote.items());
                            plugin.getSLF4JLogger().warn(
                                    "Player {} disconnected before placement refund could be applied directly. Queued for next login.",
                                    player.getUniqueId());
                        }
                );
                if (scheduled == null) {
                    recordPendingRefund(player.getUniqueId(), costQuote.items());
                    plugin.getSLF4JLogger().warn(
                            "Failed to schedule placement refund for player {}. Queued for next login.",
                            player.getUniqueId());
                }
            }
        }
    }

    /**
     * Sends the appropriate space or surrounding clearance error message to the player (#42).
     */
    public void sendClearanceError(final Player player, final AetheryteVariation variation) {
        final ClearanceSection clearance = variation.placement().clearance();
        if (clearance.radius() <= 0 && clearance.height() <= 1) {
            messages.send(player, MessageKey.ERROR_SPACE_NOT_EMPTY);
        } else {
            final int horizontalSpan = clearance.radius() * 2 + 1;
            player.sendMessage(messages.errorClearanceInsufficient(player, horizontalSpan, clearance.height()));
        }
    }

    /**
     * Spawns the backing non-ticking {@link Marker} entity with PDC data on the current region thread (#6).
     */
    private static void spawnOrUpdateMarkerEntity(final World world, final Aetheryte aetheryte) {
        final Location markerLoc = aetheryte.markerLocation(world);
        world.spawn(markerLoc, Marker.class, marker -> {
            marker.setPersistent(true);
            AetheryteRegistry.writeMarkerData(marker, aetheryte);
        });
    }

    /**
     * Removes an existing Aetheryte, despawns its backing {@link Marker} entity, and returns the creation item
     * of the matching variation to the player if permitted (#38).
     */
    public void removeAetheryte(final Player player, final UUID aetheryteId) {
        removeAetheryte(player, aetheryteId, true);
    }

    /**
     * Removes an existing Aetheryte, optionally refunding its creation item (#38, #57).
     * Hub Aetherytes with existing child Aetherytes cannot be removed by regular players; admins bypass this guard
     * and cascade-remove all hosted networks and child Aetherytes without refunding child items (#27).
     */
    public void removeAetheryte(final Player player, final UUID aetheryteId, final boolean refundItem) {
        final Optional<Aetheryte> opt = registry.getById(aetheryteId);
        if (opt.isEmpty()) {
            messages.send(player, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte aetheryte = opt.get();
        if (!refundItem && !canAdmin(player)) {
            messages.send(player, MessageKey.ERROR_NO_PERMISSION);
            return;
        }
        if (!canRemove(player, aetheryte)) {
            messages.send(player, MessageKey.ERROR_NOT_OWNER);
            return;
        }
        if (aetheryte.networkId() == null) {
            final int childCount = registry.countChildAetherytesByHub(aetheryte.id());
            if (childCount > 0 && !canAdmin(player)) {
                final int networkCount = registry.getNetworksByHub(aetheryte.id()).size();
                player.sendMessage(messages.errorHubHasChildNetworks(player, aetheryte.name(), networkCount, childCount));
                soundService.playError(player, aetheryte.variation());
                return;
            }
        }
        final World world = Bukkit.getWorld(aetheryte.worldId());
        if (world == null) {
            messages.send(player, MessageKey.ERROR_NOT_FOUND);
            return;
        }

        final Location blockLoc = aetheryte.blockLocation(world);
        Bukkit.getRegionScheduler().execute(plugin, blockLoc, () -> {
            final Optional<Aetheryte> latestOpt = registry.getById(aetheryte.id());
            if (latestOpt.isEmpty()) {
                messages.send(player, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte latest = latestOpt.get();
            if (!refundItem && !canAdmin(player)) {
                messages.send(player, MessageKey.ERROR_NO_PERMISSION);
                return;
            }
            if (!canRemove(player, latest)) {
                messages.send(player, MessageKey.ERROR_NOT_OWNER);
                return;
            }
            final int childCount = latest.networkId() == null ? registry.countChildAetherytesByHub(latest.id()) : 0;
            if (childCount > 0 && !canAdmin(player)) {
                final int networkCount = registry.getNetworksByHub(latest.id()).size();
                player.sendMessage(messages.errorHubHasChildNetworks(player, latest.name(), networkCount, childCount));
                soundService.playError(player, latest.variation());
                return;
            }

            final Aetheryte removedTarget;
            final int cascadedNetworks;
            final int cascadedChildren;
            if (childCount > 0) {
                final Optional<AetheryteRegistry.HubCascadeRemoval> cascadeOpt =
                        registry.unregisterHubCascade(world, latest.id());
                if (cascadeOpt.isEmpty()) {
                    messages.send(player, MessageKey.ERROR_NOT_FOUND);
                    return;
                }
                final AetheryteRegistry.HubCascadeRemoval cascade = cascadeOpt.get();
                removedTarget = cascade.hub();
                cascadedNetworks = cascade.removedNetworks().size();
                cascadedChildren = cascade.removedChildren().size();
                for (final Aetheryte child : cascade.removedChildren()) {
                    cleanupChildAetheryteInRegion(world, child);
                }
            } else {
                final Optional<Aetheryte> removed = registry.unregister(world, latest.id());
                if (removed.isEmpty()) {
                    messages.send(player, MessageKey.ERROR_NOT_FOUND);
                    return;
                }
                removedTarget = removed.get();
                cascadedNetworks = 0;
                cascadedChildren = 0;
            }

            cleanupPhysicalAetheryteArtifacts(world, removedTarget);
            soundService.playAtLocation(blockLoc, SoundEventType.DESTROY, removedTarget.variation());

            if (refundItem && player.getGameMode() != GameMode.CREATIVE) {
                refundItemToPlayer(player, blockLoc, removedTarget.variation());
            }
            if (cascadedChildren > 0) {
                player.sendMessage(messages.aetheryteHubCascadeRemoved(
                        player, removedTarget.name(), cascadedNetworks, cascadedChildren));
            } else if (refundItem) {
                player.sendMessage(messages.aetheryteRemoved(player, removedTarget.name()));
            } else {
                player.sendMessage(messages.get(player, MessageKey.AETHERYTE_FORCE_REMOVED, Placeholder.unparsed("name", removedTarget.name())));
            }
        });
    }

    private void cleanupChildAetheryteInRegion(final World fallbackWorld, final Aetheryte child) {
        final @Nullable World childWorld = Bukkit.getServer() != null ? Bukkit.getWorld(child.worldId()) : null;
        final World effectiveWorld = childWorld != null ? childWorld : fallbackWorld;
        modelService.unregisterAetheryte(child.id());
        hologramService.hideAetheryte(child.id());
        runOnRegion(
                effectiveWorld,
                child.blockX(),
                child.blockZ(),
                () -> cleanupPhysicalAetheryteArtifacts(effectiveWorld, child)
        );
    }

    private void cleanupPhysicalAetheryteArtifacts(final World world, final Aetheryte target) {
        removeMarkerEntitiesAt(world, target);
        // Clean up legacy Lodestone block if present from v0.1 worlds
        final Block block = world.getBlockAt(target.blockX(), target.blockY(), target.blockZ());
        if (block.getType() == Material.LODESTONE) {
            block.setType(Material.AIR, true);
        }
        modelService.unregisterAetheryte(target.id());
        hologramService.hideAetheryte(target.id());
    }

    /**
     * Renames an existing Aetheryte if the player is its owner or holds {@link Permissions#RENAME_ANY} (#57).
     */
    public void renameAetheryte(final Player player, final UUID aetheryteId, final String rawName) {
        final Optional<Aetheryte> opt = registry.getById(aetheryteId);
        if (opt.isEmpty()) {
            messages.send(player, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte current = opt.get();
        if (!canRename(player, current)) {
            messages.send(player, MessageKey.ERROR_NO_PERMISSION);
            return;
        }
        final Optional<String> validName = sanitizeName(rawName);
        if (validName.isEmpty()) {
            messages.send(player, MessageKey.ERROR_INVALID_NAME);
            return;
        }
        final String newName = validName.get();
        executeAetheryteUpdate(
                player,
                current,
                latest -> canRename(player, latest) ? null : MessageKey.ERROR_NO_PERMISSION,
                a -> a.withName(newName),
                (world, previous, updated) -> {
                    hologramService.hideAetheryte(updated.id());
                    hologramService.showAetheryte(updated);
                    player.sendMessage(messages.get(
                            player,
                            MessageKey.AETHERYTE_RENAMED,
                            Placeholder.unparsed("old_name", previous.name()),
                            Placeholder.unparsed("name", updated.name())
                    ));
                }
        );
    }

    /**
     * Transfers ownership of an Aetheryte to another player (Admin only) (#57).
     */
    public void transferOwnership(final Player actor, final UUID aetheryteId, final String targetPlayerName) {
        if (!canAdmin(actor)) {
            messages.send(actor, MessageKey.ERROR_NO_PERMISSION);
            return;
        }
        final Optional<Aetheryte> opt = registry.getById(aetheryteId);
        if (opt.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final ResolvedPlayer target = playerByNameLookup.apply(targetPlayerName);
        if (target == null) {
            actor.sendMessage(messages.get(actor, MessageKey.ERROR_PLAYER_NOT_FOUND, Placeholder.unparsed("player", targetPlayerName.strip())));
            return;
        }
        executeAetheryteUpdate(
                actor,
                opt.get(),
                latest -> canAdmin(actor) ? null : MessageKey.ERROR_NO_PERMISSION,
                a -> a.withOwner(target.id(), target.name()),
                (world, previous, updated) -> actor.sendMessage(messages.get(
                        actor,
                        MessageKey.AETHERYTE_OWNER_TRANSFERRED,
                        Placeholder.unparsed("name", updated.name()),
                        Placeholder.unparsed("owner", target.name())
                ))
        );
    }

    /**
     * Changes the variation of an existing Aetheryte and refreshes its visuals (Admin only) (#57).
     */
    public void changeVariation(final Player actor, final UUID aetheryteId, final String variationId) {
        if (!canAdmin(actor)) {
            messages.send(actor, MessageKey.ERROR_NO_PERMISSION);
            return;
        }
        final Optional<Aetheryte> opt = registry.getById(aetheryteId);
        if (opt.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final String normalizedVar = Aetheryte.normalizeVariation(variationId);
        final Optional<AetheryteVariation> variationOpt = variationRegistry.find(normalizedVar);
        if (variationOpt.isEmpty()) {
            actor.sendMessage(messages.commandUnknownVariation(actor, variationId));
            return;
        }
        final Aetheryte initial = opt.get();
        final AetheryteVariation variation = variationOpt.get();
        if (initial.networkId() == null && variation.isNetwork()) {
            messages.send(actor, MessageKey.ERROR_VARIATION_REQUIRES_HUB_NETWORK);
            return;
        }
        final int hostedCount = initial.networkId() == null ? registry.getNetworksByHub(initial.id()).size() : 0;
        if (hostedCount > 0 && !variation.canBeNetworkHub()) {
            actor.sendMessage(messages.errorHubHasNetworks(actor, initial.name(), hostedCount));
            return;
        }
        executeAetheryteUpdate(
                actor,
                initial,
                latest -> {
                    if (!canAdmin(actor)) {
                        return MessageKey.ERROR_NO_PERMISSION;
                    }
                    if (latest.networkId() == null && variation.isNetwork()) {
                        return MessageKey.ERROR_VARIATION_REQUIRES_HUB_NETWORK;
                    }
                    if (latest.networkId() == null
                            && !variation.canBeNetworkHub()
                            && !registry.getNetworksByHub(latest.id()).isEmpty()) {
                        return MessageKey.ERROR_HUB_HAS_NETWORKS;
                    }
                    return null;
                },
                a -> a.withVariation(normalizedVar),
                (world, previous, updated) -> {
                    refreshAllVisuals(world, updated, variation);
                    actor.sendMessage(messages.get(
                            actor,
                            MessageKey.AETHERYTE_VARIATION_CHANGED,
                            Placeholder.unparsed("name", updated.name()),
                            Placeholder.unparsed("variation", normalizedVar)
                    ));
                }
        );
    }

    /**
     * Re-registers client-side hologram and BetterModel entities for an Aetheryte (Admin only) (#57).
     */
    public void resyncVisuals(final Player actor, final UUID aetheryteId) {
        if (!canAdmin(actor)) {
            messages.send(actor, MessageKey.ERROR_NO_PERMISSION);
            return;
        }
        final Optional<Aetheryte> opt = registry.getById(aetheryteId);
        if (opt.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte target = opt.get();
        final World world = Bukkit.getWorld(target.worldId());
        if (world == null) {
            messages.send(actor, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        Bukkit.getRegionScheduler().execute(plugin, target.blockLocation(world), () -> {
            final Optional<Aetheryte> latestOpt = registry.getById(target.id());
            if (latestOpt.isEmpty()) {
                messages.send(actor, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            if (!canAdmin(actor)) {
                messages.send(actor, MessageKey.ERROR_NO_PERMISSION);
                return;
            }
            final Aetheryte latest = latestOpt.get();
            final AetheryteVariation variation = variationRegistry.getOrDefault(latest.variation());
            refreshAllVisuals(world, latest, variation);
            actor.sendMessage(messages.get(actor, MessageKey.AETHERYTE_VISUALS_RESYNCED, Placeholder.unparsed("name", latest.name())));
        });
    }

    /**
     * Changes the {@link AetheryteVisibility} of an existing Aetheryte (or its owning {@link AetheryteNetwork})
     * (#24, #27), charging the target visibility's full placement cost (#25).
     */
    public void changeVisibility(
            final Player actor,
            final UUID aetheryteId,
            final AetheryteVisibility targetVisibility
    ) {
        final Optional<Aetheryte> targetOpt = registry.getById(aetheryteId);
        if (targetOpt.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte initial = targetOpt.get();
        final @Nullable AetheryteNetwork network = networkFor(initial);
        if (network != null) {
            if (!Permissions.canManageNetwork(actor, actor.getUniqueId(), network)) {
                messages.send(actor, MessageKey.ERROR_CANNOT_MANAGE_NETWORK);
                return;
            }
        } else if (!canManageVisibility(actor, initial)) {
            messages.send(actor, MessageKey.ERROR_NOT_OWNER);
            return;
        }
        final AetheryteVisibility currentVisibility = network != null ? network.visibility() : initial.visibility();
        if (currentVisibility == targetVisibility) {
            messages.send(actor, MessageKey.ERROR_VISIBILITY_UNCHANGED);
            return;
        }

        final String normalizedVar = network != null
                ? resolveNetworkVisibilityVariationId(network, initial.variation())
                : Aetheryte.normalizeVariation(initial.variation());
        final UUID costOwnerId = network != null ? network.ownerId() : initial.ownerId();
        final @Nullable VisibilityChargeContext chargeContext =
                chargeVisibilityChange(actor, costOwnerId, normalizedVar, targetVisibility);
        if (chargeContext == null) {
            return;
        }
        final CostQuote finalChargedCost = chargeContext.chargedCost();
        final EconomyProvider activeEconomy = chargeContext.economy();
        final Runnable rollbackCharge = chargeContext.rollback();

        if (network != null) {
            final World world = Bukkit.getWorld(network.worldId());
            if (world == null) {
                rollbackCharge.run();
                messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            executeNetworkVisibilityChange(
                    actor,
                    network.id(),
                    currentVisibility,
                    targetVisibility,
                    world,
                    initial.blockLocation(world),
                    finalChargedCost,
                    activeEconomy,
                    rollbackCharge
            );
            return;
        }

        executeAetheryteUpdate(
                actor,
                initial,
                current -> {
                    if (!canManageVisibility(actor, current)) {
                        return MessageKey.ERROR_NOT_OWNER;
                    }
                    if (current.visibility() != currentVisibility) {
                        return MessageKey.ERROR_NOT_FOUND;
                    }
                    return null;
                },
                current -> current.withVisibility(targetVisibility),
                (world, previous, updated) -> {
                    hologramService.showAetheryte(updated);
                    actor.sendMessage(messages.aetheryteVisibilityChanged(actor, updated));
                    if (!finalChargedCost.isFree()) {
                        actor.sendMessage(messages.aetheryteVisibilityCostCharged(
                                actor,
                                CostFormatter.format(messages.locale(actor), finalChargedCost, activeEconomy, messages, false)
                        ));
                    }
                },
                rollbackCharge
        );
    }

    /**
     * Resolves the variation id used for network visibility costs (preferring the network's Hub variation) (#27).
     */
    public String resolveNetworkVisibilityVariationId(
            final AetheryteNetwork network,
            final String fallbackVariation
    ) {
        if (network.hubAetheryteId() != null) {
            final @Nullable Aetheryte hub = registry.getById(network.hubAetheryteId()).orElse(null);
            if (hub != null) {
                return Aetheryte.normalizeVariation(hub.variation());
            }
        }
        return Aetheryte.normalizeVariation(fallbackVariation);
    }

    /**
     * Changes the visibility of an {@link AetheryteNetwork} directly by its ID from a Hub management dialog (#27).
     */
    public void changeNetworkVisibilityById(
            final Player actor,
            final UUID networkId,
            final AetheryteVisibility targetVisibility
    ) {
        final Optional<AetheryteNetwork> netOpt = registry.getNetworkById(networkId);
        if (netOpt.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final AetheryteNetwork network = netOpt.get();
        if (!Permissions.canManageNetwork(actor, actor.getUniqueId(), network)) {
            messages.send(actor, MessageKey.ERROR_CANNOT_MANAGE_NETWORK);
            return;
        }
        if (network.visibility() == targetVisibility) {
            messages.send(actor, MessageKey.ERROR_VISIBILITY_UNCHANGED);
            return;
        }
        final World world = Bukkit.getWorld(network.worldId());
        if (world == null) {
            messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final @Nullable Aetheryte hub = network.hubAetheryteId() != null
                ? registry.getById(network.hubAetheryteId()).orElse(null)
                : null;
        final String normalizedVar = resolveNetworkVisibilityVariationId(network, Aetheryte.DEFAULT_VARIATION);
        final @Nullable VisibilityChargeContext chargeContext =
                chargeVisibilityChange(actor, network.ownerId(), normalizedVar, targetVisibility);
        if (chargeContext == null) {
            return;
        }
        final Location regionLocation = hub != null ? hub.blockLocation(world) : world.getSpawnLocation();
        executeNetworkVisibilityChange(
                actor,
                network.id(),
                network.visibility(),
                targetVisibility,
                world,
                regionLocation,
                chargeContext.chargedCost(),
                chargeContext.economy(),
                chargeContext.rollback()
        );
    }

    private record VisibilityChargeContext(
            CostQuote chargedCost,
            EconomyProvider economy,
            Runnable rollback
    ) {
    }

    private @Nullable VisibilityChargeContext chargeVisibilityChange(
            final Player actor,
            final UUID ownerId,
            final String normalizedVar,
            final AetheryteVisibility targetVisibility
    ) {
        final AetheryteVariation variation = variationRegistry.getOrDefault(normalizedVar);
        final CostBundle placementCostBundle = new CostBundle(resolvePlacementCostEntries(variation, targetVisibility));
        final EconomyProvider activeEconomy = this.economyProvider;
        final boolean creative = actor.getGameMode() == GameMode.CREATIVE;
        final boolean bypassCost = Permissions.canBypassPlaceCost(actor);

        CostQuote chargedCost = CostQuote.FREE;
        if (!creative && !bypassCost && !placementCostBundle.isEmpty()) {
            final CostQuote targetQuote = computePlacementCostQuote(
                    actor, ownerId, normalizedVar, targetVisibility, activeEconomy);
            if (!targetQuote.isFree()) {
                if (!targetQuote.affordable()) {
                    final Component reason = CostFormatter.formatMissingRequirements(
                            actor, targetQuote, activeEconomy, messages);
                    actor.sendMessage(messages.get(
                            actor,
                            MessageKey.ERROR_PLACEMENT_COST_INSUFFICIENT,
                            Placeholder.component("reason", reason)
                    ));
                    soundService.playError(actor, normalizedVar);
                    return null;
                }
                final CostBundle.ChargeResult chargeResult = placementCostBundle.chargeWithResult(
                        actor, targetQuote, activeEconomy);
                if (!chargeResult.success()) {
                    if (!chargeResult.unrefundedItems().isEmpty()) {
                        recordPendingRefund(actor.getUniqueId(), chargeResult.unrefundedItems());
                    }
                    final Component reason = CostFormatter.formatMissingRequirements(
                            actor, targetQuote, activeEconomy, messages);
                    actor.sendMessage(messages.get(
                            actor,
                            MessageKey.ERROR_PLACEMENT_COST_INSUFFICIENT,
                            Placeholder.component("reason", reason)
                    ));
                    soundService.playError(actor, normalizedVar);
                    return null;
                }
                chargedCost = chargeResult.chargedQuote();
            }
        }
        final CostQuote finalChargedCost = chargedCost;
        final Runnable rollbackCharge = () -> {
            if (!finalChargedCost.isFree()) {
                refundCostQuoteToPlayer(actor, placementCostBundle, finalChargedCost, activeEconomy);
            }
        };
        return new VisibilityChargeContext(finalChargedCost, activeEconomy, rollbackCharge);
    }

    private void executeNetworkVisibilityChange(
            final Player actor,
            final UUID networkId,
            final AetheryteVisibility expectedCurrent,
            final AetheryteVisibility targetVisibility,
            final World world,
            final Location regionLocation,
            final CostQuote chargedCost,
            final EconomyProvider activeEconomy,
            final Runnable rollbackCharge
    ) {
        executeNetworkUpdate(
                actor,
                networkId,
                world,
                regionLocation,
                currentNet -> {
                    if (!Permissions.canManageNetwork(actor, actor.getUniqueId(), currentNet)) {
                        return MessageKey.ERROR_CANNOT_MANAGE_NETWORK;
                    }
                    if (currentNet.visibility() != expectedCurrent) {
                        return MessageKey.ERROR_VISIBILITY_UNCHANGED;
                    }
                    return null;
                },
                currentNet -> currentNet.withVisibility(targetVisibility),
                (w, updatedNet) -> {
                    refreshNetworkMemberHolograms(w, updatedNet.id());
                    actor.sendMessage(messages.aetheryteVisibilityChanged(
                            actor, updatedNet.name(), updatedNet.visibility()));
                    if (!chargedCost.isFree()) {
                        actor.sendMessage(messages.aetheryteVisibilityCostCharged(
                                actor,
                                CostFormatter.format(messages.locale(actor), chargedCost, activeEconomy, messages, false)
                        ));
                    }
                },
                rollbackCharge
        );
    }

    /**
     * Creates a new {@link AetheryteNetwork} attached to the specified {@code normal} Hub Aetheryte (#27).
     */
    public void createNetworkOnHub(
            final Player actor,
            final UUID hubId,
            final String rawNetworkName,
            final AetheryteVisibility initialVisibility
    ) {
        final Optional<Aetheryte> hubOpt = registry.getById(hubId);
        if (hubOpt.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte hub = hubOpt.get();
        if (hub.networkId() != null) {
            messages.send(actor, MessageKey.ERROR_HUB_NOT_ALLOWED);
            soundService.playError(actor, hub.variation());
            return;
        }
        final String hubVarId = Aetheryte.normalizeVariation(hub.variation());
        final AetheryteVariation hubVar = variationRegistry.getOrDefault(hubVarId);
        if (!hubVar.canBeNetworkHub()) {
            messages.send(actor, MessageKey.ERROR_HUB_NOT_ALLOWED);
            soundService.playError(actor, hubVarId);
            return;
        }
        if (!Permissions.canManageHub(actor, actor.getUniqueId(), hub)) {
            messages.send(actor, MessageKey.ERROR_CANNOT_MANAGE_HUB);
            soundService.playError(actor, hubVarId);
            return;
        }
        final Optional<String> validName = sanitizeName(rawNetworkName);
        if (validName.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_INVALID_NAME);
            return;
        }
        final World world = Bukkit.getWorld(hub.worldId());
        if (world == null) {
            messages.send(actor, MessageKey.ERROR_NOT_FOUND);
            return;
        }

        final UUID networkOwnerId = hub.ownerId();
        final boolean bypassLimit = Permissions.canBypassLimit(actor);
        final int maxGlobal = bypassLimit ? -1 : maxNetworksPerPlayerSupplier.getAsInt();
        final int maxVar = bypassLimit ? -1 : hubVar.network().limit().maxPerPlayerOrDefault();
        if (maxGlobal >= 0 && registry.countNetworksByOwner(networkOwnerId) >= maxGlobal) {
            actor.sendMessage(messages.errorNetworkLimitGlobal(actor, maxGlobal));
            soundService.playError(actor, hubVarId);
            return;
        }
        if (maxVar >= 0 && registry.countNetworksByOwnerAndVariation(networkOwnerId, hubVarId) >= maxVar) {
            actor.sendMessage(messages.errorNetworkLimitVariation(actor, hubVar.displayName(), maxVar));
            soundService.playError(actor, hubVarId);
            return;
        }

        final CostBundle createBundle = new CostBundle(hubVar.network().cost().create());
        final EconomyProvider activeEconomy = this.economyProvider;
        final boolean creative = actor.getGameMode() == GameMode.CREATIVE;
        final boolean bypassCost = Permissions.canBypassPlaceCost(actor);
        CostQuote chargedCost = CostQuote.FREE;
        if (!creative && !bypassCost && !createBundle.isEmpty()) {
            final Map<String, Double> costVars = Map.of(
                    "owned_count", (double) registry.countByOwner(networkOwnerId),
                    "variation_count", (double) registry.countByOwnerAndVariation(networkOwnerId, hubVarId)
            );
            final CostQuote quoted = createBundle.quote(actor, costVars, activeEconomy);
            if (!quoted.isFree()) {
                if (!quoted.affordable()) {
                    final Component reason = CostFormatter.formatMissingRequirements(actor, quoted, activeEconomy, messages);
                    actor.sendMessage(messages.get(
                            actor,
                            MessageKey.ERROR_PLACEMENT_COST_INSUFFICIENT,
                            Placeholder.component("reason", reason)
                    ));
                    soundService.playError(actor, hubVarId);
                    return;
                }
                final CostBundle.ChargeResult chargeResult = createBundle.chargeWithResult(actor, quoted, activeEconomy);
                if (!chargeResult.success()) {
                    if (!chargeResult.unrefundedItems().isEmpty()) {
                        recordPendingRefund(actor.getUniqueId(), chargeResult.unrefundedItems());
                    }
                    final Component reason = CostFormatter.formatMissingRequirements(actor, quoted, activeEconomy, messages);
                    actor.sendMessage(messages.get(
                            actor,
                            MessageKey.ERROR_PLACEMENT_COST_INSUFFICIENT,
                            Placeholder.component("reason", reason)
                    ));
                    soundService.playError(actor, hubVarId);
                    return;
                }
                chargedCost = chargeResult.chargedQuote();
            }
        }
        final CostQuote finalChargedCost = chargedCost;
        final Runnable rollbackCharge = () -> {
            if (!finalChargedCost.isFree()) {
                refundCostQuoteToPlayer(actor, createBundle, finalChargedCost, activeEconomy);
            }
        };

        final AetheryteVisibility visibility = initialVisibility != null ? initialVisibility : AetheryteVisibility.PUBLIC;
        final AetheryteNetwork created = new AetheryteNetwork(
                UUID.randomUUID(),
                validName.get(),
                world.getUID(),
                world.getName(),
                hub.ownerId(),
                hub.ownerName() != null ? hub.ownerName() : actor.getName(),
                System.currentTimeMillis(),
                visibility,
                Set.of(),
                hub.id()
        );
        Bukkit.getRegionScheduler().execute(plugin, hub.blockLocation(world), () -> {
            final Optional<Aetheryte> latestHubOpt = registry.getById(hub.id());
            if (latestHubOpt.isEmpty()) {
                rollbackCharge.run();
                messages.send(actor, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte latestHub = latestHubOpt.get();
            final AetheryteVariation latestVar = variationRegistry.getOrDefault(latestHub.variation());
            if (latestHub.networkId() != null || !latestVar.canBeNetworkHub()) {
                rollbackCharge.run();
                messages.send(actor, MessageKey.ERROR_HUB_NOT_ALLOWED);
                return;
            }
            if (!Permissions.canManageHub(actor, actor.getUniqueId(), latestHub)) {
                rollbackCharge.run();
                messages.send(actor, MessageKey.ERROR_CANNOT_MANAGE_HUB);
                return;
            }
            final RegistrationOutcome outcome = registry.tryCreateNetwork(world, created, maxGlobal, maxVar);
            if (outcome != RegistrationOutcome.REGISTERED) {
                rollbackCharge.run();
                switch (outcome) {
                    case GLOBAL_NETWORK_LIMIT_REACHED ->
                            actor.sendMessage(messages.errorNetworkLimitGlobal(actor, maxGlobal));
                    case VARIATION_NETWORK_LIMIT_REACHED ->
                            actor.sendMessage(messages.errorNetworkLimitVariation(actor, latestVar.displayName(), maxVar));
                    default -> messages.send(actor, MessageKey.ERROR_NETWORK_HUB_REQUIRED);
                }
                soundService.playError(actor, latestHub.variation());
                return;
            }
            actor.sendMessage(messages.aetheryteNetworkCreated(actor, created, latestHub.name()));
            if (!finalChargedCost.isFree()) {
                actor.sendMessage(messages.get(
                        actor,
                        MessageKey.AETHERYTE_NETWORK_CREATE_COST_PAID,
                        Placeholder.component("cost", CostFormatter.format(messages.locale(actor), finalChargedCost, activeEconomy, messages, false))
                ));
            }
        });
    }

    /**
     * Deletes an {@link AetheryteNetwork} by ID. Fails when child Aetherytes exist unless {@code allowCascade}
     * is {@code true} and the actor has admin privileges (#27).
     */
    public void deleteNetworkById(final Player actor, final UUID networkId, final boolean allowCascade) {
        final Optional<AetheryteNetwork> netOpt = registry.getNetworkById(networkId);
        if (netOpt.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final AetheryteNetwork network = netOpt.get();
        if (!Permissions.canManageNetwork(actor, actor.getUniqueId(), network)) {
            messages.send(actor, MessageKey.ERROR_CANNOT_MANAGE_NETWORK);
            return;
        }
        final World world = Bukkit.getWorld(network.worldId());
        if (world == null) {
            messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final @Nullable Aetheryte hub = network.hubAetheryteId() != null
                ? registry.getById(network.hubAetheryteId()).orElse(null)
                : null;
        final Location regionLoc = hub != null ? hub.blockLocation(world) : world.getSpawnLocation();
        Bukkit.getRegionScheduler().execute(plugin, regionLoc, () -> {
            final Optional<AetheryteNetwork> latestNetOpt = registry.getNetworkById(networkId);
            if (latestNetOpt.isEmpty()) {
                messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            final AetheryteNetwork latestNet = latestNetOpt.get();
            if (!Permissions.canManageNetwork(actor, actor.getUniqueId(), latestNet)) {
                messages.send(actor, MessageKey.ERROR_CANNOT_MANAGE_NETWORK);
                return;
            }
            final List<Aetheryte> children = registry.getChildAetherytesInNetwork(networkId);
            if (!children.isEmpty() && (!allowCascade || !canAdmin(actor))) {
                actor.sendMessage(messages.errorNetworkHasAetherytes(actor, latestNet.name(), children.size()));
                soundService.playError(actor, hub != null ? hub.variation() : Aetheryte.DEFAULT_VARIATION);
                return;
            }
            for (final Aetheryte child : children) {
                if (registry.unregister(world, child.id()).isPresent()) {
                    cleanupChildAetheryteInRegion(world, child);
                }
            }
            registry.unregisterNetwork(world, networkId);
            actor.sendMessage(messages.aetheryteNetworkDeleted(actor, latestNet));
        });
    }

    /**
     * Renames the {@link AetheryteNetwork} containing {@code aetheryteId} (#27).
     */
    public void renameNetwork(final Player actor, final UUID aetheryteId, final String rawNetworkName) {
        final Optional<Aetheryte> targetOpt = registry.getById(aetheryteId);
        if (targetOpt.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final @Nullable AetheryteNetwork network = networkFor(targetOpt.get());
        if (network == null) {
            messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        renameNetworkById(actor, network.id(), rawNetworkName);
    }

    /**
     * Renames an {@link AetheryteNetwork} directly by its ID (#27).
     */
    public void renameNetworkById(final Player actor, final UUID networkId, final String rawNetworkName) {
        final Optional<AetheryteNetwork> netOpt = registry.getNetworkById(networkId);
        if (netOpt.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final AetheryteNetwork network = netOpt.get();
        if (!Permissions.canManageNetwork(actor, actor.getUniqueId(), network)) {
            messages.send(actor, MessageKey.ERROR_CANNOT_MANAGE_NETWORK);
            return;
        }
        final Optional<String> validName = sanitizeName(rawNetworkName);
        if (validName.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_INVALID_NAME);
            return;
        }
        final String newName = validName.get();
        final World world = Bukkit.getWorld(network.worldId());
        if (world == null) {
            messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        executeNetworkUpdate(
                actor,
                network.id(),
                world,
                networkRegionLocation(world, network),
                currentNet -> Permissions.canManageNetwork(actor, actor.getUniqueId(), currentNet)
                        ? null
                        : MessageKey.ERROR_CANNOT_MANAGE_NETWORK,
                currentNet -> currentNet.withName(newName),
                (w, updatedNet) -> {
                    refreshNetworkMemberHolograms(w, updatedNet.id());
                    actor.sendMessage(messages.aetheryteNetworkRenamed(actor, updatedNet));
                },
                () -> {}
        );
    }

    /**
     * Adds an invited player to an Aetheryte or its owning network (#24, #27).
     */
    public void addInvitee(final Player actor, final UUID aetheryteId, final String targetPlayerName) {
        final Optional<Aetheryte> targetOpt = registry.getById(aetheryteId);
        if (targetOpt.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte target = targetOpt.get();
        final @Nullable AetheryteNetwork network = networkFor(target);
        if (network != null) {
            addNetworkInviteeById(actor, network.id(), targetPlayerName);
            return;
        }
        if (!canManageVisibility(actor, target)) {
            messages.send(actor, MessageKey.ERROR_NOT_OWNER);
            return;
        }
        final @Nullable ResolvedPlayer resolved = playerByNameLookup.apply(targetPlayerName.strip());
        if (resolved == null) {
            messages.send(actor, MessageKey.ERROR_PLAYER_NOT_FOUND, Placeholder.unparsed("player", targetPlayerName.strip()));
            return;
        }
        if (target.ownerId().equals(resolved.id())) {
            messages.send(actor, MessageKey.ERROR_INVITE_SELF);
            return;
        }
        if (target.invitedPlayers().contains(resolved.id())) {
            messages.send(actor, MessageKey.ERROR_ALREADY_INVITED, Placeholder.unparsed("player", resolved.name()));
            return;
        }

        executeAetheryteUpdate(
                actor,
                target,
                current -> {
                    if (!canManageVisibility(actor, current)) {
                        return MessageKey.ERROR_NOT_OWNER;
                    }
                    if (current.ownerId().equals(resolved.id())) {
                        return MessageKey.ERROR_INVITE_SELF;
                    }
                    if (current.invitedPlayers().contains(resolved.id())) {
                        return MessageKey.ERROR_ALREADY_INVITED;
                    }
                    return null;
                },
                current -> current.addInvitee(resolved.id()),
                (world, previous, updated) -> {
                    hologramService.showAetheryte(updated);
                    actor.sendMessage(messages.aetheryteInviteeAdded(actor, updated, resolved.name()));
                }
        );
    }

    /**
     * Adds an invited player directly to an {@link AetheryteNetwork} by its ID (#27).
     */
    public void addNetworkInviteeById(final Player actor, final UUID networkId, final String targetPlayerName) {
        final Optional<AetheryteNetwork> netOpt = registry.getNetworkById(networkId);
        if (netOpt.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final AetheryteNetwork network = netOpt.get();
        if (!Permissions.canManageNetwork(actor, actor.getUniqueId(), network)) {
            messages.send(actor, MessageKey.ERROR_CANNOT_MANAGE_NETWORK);
            return;
        }
        final @Nullable ResolvedPlayer resolved = playerByNameLookup.apply(targetPlayerName.strip());
        if (resolved == null) {
            messages.send(actor, MessageKey.ERROR_PLAYER_NOT_FOUND, Placeholder.unparsed("player", targetPlayerName.strip()));
            return;
        }
        if (network.ownerId().equals(resolved.id())) {
            messages.send(actor, MessageKey.ERROR_INVITE_SELF);
            return;
        }
        if (network.invitedPlayers().contains(resolved.id())) {
            messages.send(actor, MessageKey.ERROR_ALREADY_INVITED, Placeholder.unparsed("player", resolved.name()));
            return;
        }
        final World world = Bukkit.getWorld(network.worldId());
        if (world == null) {
            messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        executeNetworkUpdate(
                actor,
                network.id(),
                world,
                networkRegionLocation(world, network),
                currentNet -> {
                    if (!Permissions.canManageNetwork(actor, actor.getUniqueId(), currentNet)) {
                        return MessageKey.ERROR_CANNOT_MANAGE_NETWORK;
                    }
                    if (currentNet.ownerId().equals(resolved.id())) {
                        return MessageKey.ERROR_INVITE_SELF;
                    }
                    if (currentNet.invitedPlayers().contains(resolved.id())) {
                        return MessageKey.ERROR_ALREADY_INVITED;
                    }
                    return null;
                },
                currentNet -> currentNet.addInvitee(resolved.id()),
                (w, updatedNet) -> {
                    refreshNetworkMemberHolograms(w, updatedNet.id());
                    actor.sendMessage(messages.aetheryteInviteeAdded(actor, updatedNet.name(), resolved.name()));
                },
                () -> {}
        );
    }

    /**
     * Removes an invited player from an Aetheryte or its owning network (#24, #27).
     */
    public void removeInvitee(final Player actor, final UUID aetheryteId, final UUID inviteeId) {
        final Optional<Aetheryte> targetOpt = registry.getById(aetheryteId);
        if (targetOpt.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte target = targetOpt.get();
        final @Nullable AetheryteNetwork network = networkFor(target);
        if (network != null) {
            removeNetworkInviteeById(actor, network.id(), inviteeId);
            return;
        }
        if (!canManageVisibility(actor, target)) {
            messages.send(actor, MessageKey.ERROR_NOT_OWNER);
            return;
        }
        if (!target.invitedPlayers().contains(inviteeId)) {
            messages.send(actor, MessageKey.ERROR_NOT_INVITED);
            return;
        }
        final String inviteeName = resolvePlayerName(inviteeId, actor);

        executeAetheryteUpdate(
                actor,
                target,
                current -> {
                    if (!canManageVisibility(actor, current)) {
                        return MessageKey.ERROR_NOT_OWNER;
                    }
                    if (!current.invitedPlayers().contains(inviteeId)) {
                        return MessageKey.ERROR_NOT_INVITED;
                    }
                    return null;
                },
                current -> current.removeInvitee(inviteeId),
                (world, previous, updated) -> {
                    hologramService.showAetheryte(updated);
                    actor.sendMessage(messages.aetheryteInviteeRemoved(actor, updated, inviteeName));
                }
        );
    }

    /**
     * Removes an invited player directly from an {@link AetheryteNetwork} by its ID (#27).
     */
    public void removeNetworkInviteeById(final Player actor, final UUID networkId, final UUID inviteeId) {
        final Optional<AetheryteNetwork> netOpt = registry.getNetworkById(networkId);
        if (netOpt.isEmpty()) {
            messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final AetheryteNetwork network = netOpt.get();
        if (!Permissions.canManageNetwork(actor, actor.getUniqueId(), network)) {
            messages.send(actor, MessageKey.ERROR_CANNOT_MANAGE_NETWORK);
            return;
        }
        if (!network.invitedPlayers().contains(inviteeId)) {
            messages.send(actor, MessageKey.ERROR_NOT_INVITED);
            return;
        }
        final String inviteeName = resolvePlayerName(inviteeId, actor);
        final World world = Bukkit.getWorld(network.worldId());
        if (world == null) {
            messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        executeNetworkUpdate(
                actor,
                network.id(),
                world,
                networkRegionLocation(world, network),
                currentNet -> {
                    if (!Permissions.canManageNetwork(actor, actor.getUniqueId(), currentNet)) {
                        return MessageKey.ERROR_CANNOT_MANAGE_NETWORK;
                    }
                    if (!currentNet.invitedPlayers().contains(inviteeId)) {
                        return MessageKey.ERROR_NOT_INVITED;
                    }
                    return null;
                },
                currentNet -> currentNet.removeInvitee(inviteeId),
                (w, updatedNet) -> {
                    refreshNetworkMemberHolograms(w, updatedNet.id());
                    actor.sendMessage(messages.aetheryteInviteeRemoved(actor, updatedNet.name(), inviteeName));
                },
                () -> {}
        );
    }

    private Location networkRegionLocation(final World world, final AetheryteNetwork network) {
        if (network.hubAetheryteId() != null) {
            final Optional<Aetheryte> hub = registry.getById(network.hubAetheryteId());
            if (hub.isPresent() && hub.get().worldId().equals(world.getUID())) {
                return hub.get().blockLocation(world);
            }
        }
        final List<Aetheryte> children = registry.getChildAetherytesInNetwork(network.id());
        if (!children.isEmpty()) {
            return children.getFirst().blockLocation(world);
        }
        return world.getSpawnLocation();
    }

    private void refundCostQuoteToPlayer(
            final Player player,
            final CostBundle costBundle,
            final CostQuote costQuote,
            final EconomyProvider paymentProvider
    ) {
        if (costQuote.isFree()) {
            return;
        }
        try {
            final ScheduledTask scheduled = player.getScheduler().run(
                    plugin,
                    t -> {
                        final CostBundle.RefundResult result = costBundle.refundWithResult(player, costQuote, paymentProvider);
                        if (!result.success()) {
                            recordPendingRefund(player.getUniqueId(), result.unrefundedItems());
                        }
                    },
                    () -> recordPendingRefund(player.getUniqueId(), costQuote.items())
            );
            if (scheduled == null) {
                recordPendingRefund(player.getUniqueId(), costQuote.items());
            }
        } catch (final Throwable t) {
            recordPendingRefund(player.getUniqueId(), costQuote.items());
        }
    }

    @FunctionalInterface
    private interface AetheryteUpdateCallback {
        void onUpdated(World world, Aetheryte previous, Aetheryte updated);
    }

    @FunctionalInterface
    private interface NetworkUpdateCallback {
        void onUpdated(World world, AetheryteNetwork updated);
    }

    private void executeNetworkUpdate(
            final Player actor,
            final UUID networkId,
            final World world,
            final Location regionLocation,
            final Function<AetheryteNetwork, @Nullable MessageKey> regionValidator,
            final UnaryOperator<AetheryteNetwork> updater,
            final NetworkUpdateCallback onUpdated,
            final Runnable onRejected
    ) {
        Bukkit.getRegionScheduler().execute(plugin, regionLocation, () -> {
            final Optional<AetheryteNetwork> latestOpt = registry.getNetworkById(networkId);
            if (latestOpt.isEmpty()) {
                onRejected.run();
                messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            final MessageKey validationError = regionValidator.apply(latestOpt.get());
            if (validationError != null) {
                onRejected.run();
                messages.send(actor, validationError);
                return;
            }
            final Optional<AetheryteNetwork> updatedOpt = registry.updateNetwork(world, networkId, updater);
            if (updatedOpt.isEmpty()) {
                onRejected.run();
                messages.send(actor, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            onUpdated.onUpdated(world, updatedOpt.get());
        });
    }

    private void refreshNetworkMemberHolograms(final World world, final UUID networkId) {
        final UUID worldId = world.getUID();
        for (final Aetheryte member : registry.getByWorld(worldId)) {
            if (networkId.equals(member.networkId())) {
                Bukkit.getRegionScheduler().execute(plugin, member.blockLocation(world), () -> hologramService.showAetheryte(member));
            }
        }
    }

    private void executeAetheryteUpdate(
            final Player actor,
            final Aetheryte target,
            final Function<Aetheryte, @Nullable MessageKey> regionValidator,
            final UnaryOperator<Aetheryte> updater,
            final AetheryteUpdateCallback onUpdated
    ) {
        executeAetheryteUpdate(actor, target, regionValidator, updater, onUpdated, () -> {});
    }

    private void executeAetheryteUpdate(
            final Player actor,
            final Aetheryte target,
            final Function<Aetheryte, @Nullable MessageKey> regionValidator,
            final UnaryOperator<Aetheryte> updater,
            final AetheryteUpdateCallback onUpdated,
            final Runnable onRejected
    ) {
        final World world = Bukkit.getWorld(target.worldId());
        if (world == null) {
            onRejected.run();
            messages.send(actor, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        Bukkit.getRegionScheduler().execute(plugin, target.blockLocation(world), () -> {
            final Optional<Aetheryte> latestOpt = registry.getById(target.id());
            if (latestOpt.isEmpty()) {
                onRejected.run();
                messages.send(actor, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final MessageKey validationError = regionValidator.apply(latestOpt.get());
            if (validationError != null) {
                onRejected.run();
                messages.send(actor, validationError);
                return;
            }
            final AtomicReference<@Nullable Aetheryte> previousRef = new AtomicReference<>();
            final Optional<Aetheryte> updatedOpt = registry.update(world, target.id(), existing -> {
                previousRef.set(existing);
                return updater.apply(existing);
            });
            final Aetheryte previous = previousRef.get();
            if (updatedOpt.isEmpty() || previous == null) {
                onRejected.run();
                messages.send(actor, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte updated = updatedOpt.get();
            updateMarkerDataAt(world, updated);
            onUpdated.onUpdated(world, previous, updated);
        });
    }

    private void refreshAllVisuals(final World world, final Aetheryte aetheryte, final AetheryteVariation variation) {
        modelService.unregisterAetheryte(aetheryte.id());
        modelService.registerAetheryte(aetheryte, variation, world);
        hologramService.hideAetheryte(aetheryte.id());
        hologramService.showAetheryte(aetheryte);
    }

    /**
     * Removes all backing {@link Marker} entities associated with the given Aetheryte in its chunk.
     */
    private static void removeMarkerEntitiesAt(final World world, final Aetheryte target) {
        forEachMarkerEntityAt(world, target, Entity::remove);
    }

    /**
     * Updates PDC data on all backing {@link Marker} entities associated with the given Aetheryte in its chunk.
     */
    private static void updateMarkerDataAt(final World world, final Aetheryte updated) {
        forEachMarkerEntityAt(world, updated, marker -> AetheryteRegistry.writeMarkerData(marker, updated));
    }

    private static void forEachMarkerEntityAt(
            final World world,
            final Aetheryte target,
            final Consumer<Marker> action
    ) {
        final @Nullable Chunk chunk = world.getChunkAt(target.blockX() >> 4, target.blockZ() >> 4);
        if (chunk == null) {
            return;
        }
        for (final Entity entity : chunk.getEntities()) {
            if (entity instanceof Marker marker) {
                final Optional<Aetheryte> data = AetheryteRegistry.readMarkerData(marker);
                if (data.isPresent() && data.get().id().equals(target.id())) {
                    action.accept(marker);
                }
            }
        }
    }

    /**
     * Warps a player to the specified Aetheryte using Folia-compatible region checks and {@code teleportAsync}
     * invoked from the player's entity scheduler (#11, #12, #41).
     */
    public void warpToAetheryte(final Player player, final UUID destinationId) {
        warpToAetheryte(player, null, destinationId);
    }

    /**
     * Warps a player from {@code source} (optional) to the specified destination Aetheryte after verifying
     * permissions, costs, and landing safety (#11, #12, #41).
     */
    public void warpToAetheryte(
            final Player player,
            final @Nullable Aetheryte source,
            final UUID destinationId
    ) {
        final UUID playerId = player.getUniqueId();
        if (playerId != null && activeCasts.containsKey(playerId)) {
            cancelCast(player, CastCancelReason.NEW_WARP);
        }
        if (playerId != null && !inFlightWarps.add(playerId)) {
            return;
        }

        final Optional<Aetheryte> opt = registry.getById(destinationId);
        if (opt.isEmpty()) {
            if (playerId != null) {
                inFlightWarps.remove(playerId);
            }
            messages.send(player, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte destination = opt.get();

        if (source != null && !isWithinReach(player, source)) {
            if (playerId != null) {
                inFlightWarps.remove(playerId);
            }
            messages.send(player, MessageKey.ERROR_TOO_FAR);
            soundService.playError(player, source.variation());
            return;
        }

        final WarpEvaluation evaluation = evaluateWarp(player, source, destination);
        if (!evaluation.allowed()) {
            if (playerId != null) {
                inFlightWarps.remove(playerId);
            }
            final Component reason = evaluation.denyReason() != null
                    ? evaluation.denyReason()
                    : messages.get(player, MessageKey.ERROR_WARP_REQUIREMENTS_NOT_MET);
            player.sendMessage(messages.errorWarpDenied(player, reason));
            soundService.playError(player, source != null ? source.variation() : destination.variation());
            return;
        }

        final World targetWorld = Bukkit.getWorld(destination.worldId());
        if (targetWorld == null) {
            if (playerId != null) {
                inFlightWarps.remove(playerId);
            }
            messages.send(player, MessageKey.ERROR_NOT_FOUND);
            return;
        }

        final Location checkLoc = destination.blockLocation(targetWorld);
        final float yaw = player.getYaw();
        final float pitch = player.getPitch();
        final AetheryteVariation destVariation = variationRegistry.getOrDefault(destination.variation());
        final CastSection.Resolved resolvedCast = resolveWarpCast(source, destination);

        final AtomicBoolean regionTaskEntered = new AtomicBoolean(false);
        try {
            Bukkit.getRegionScheduler().execute(plugin, checkLoc, () -> {
                regionTaskEntered.set(true);
                try {
                final Optional<Location> safeLanding = LandingResolver.resolveForVariation(
                        targetWorld,
                        destination.blockX(),
                        destination.blockY(),
                        destination.blockZ(),
                        yaw,
                        pitch,
                        destVariation
                );
                if (safeLanding.isEmpty()) {
                    if (playerId != null) {
                        inFlightWarps.remove(playerId);
                    }
                    messages.send(player, MessageKey.ERROR_DESTINATION_UNSAFE);
                    soundService.playError(player, source != null ? source.variation() : destination.variation());
                    return;
                }
                final Location destinationLoc = safeLanding.get();

                final ScheduledTask warpTask = player.getScheduler().run(plugin, task -> {
                    if (resolvedCast.hasCastTime()) {
                        startWarpCast(player, playerId, source, destination, targetWorld, destinationLoc, resolvedCast);
                    } else {
                        executeWarpTeleport(player, playerId, source, destination, targetWorld, destinationLoc, resolvedCast);
                    }
                }, () -> {
                    if (playerId != null) {
                        inFlightWarps.remove(playerId);
                    }
                });
                if (warpTask == null && playerId != null) {
                    inFlightWarps.remove(playerId);
                }
            } catch (final Throwable t) {
                if (playerId != null) {
                    inFlightWarps.remove(playerId);
                }
                plugin.getSLF4JLogger().error(
                        "Unexpected error during warp landing resolution for player {} to {}",
                        player.getName(),
                        destination.id(),
                        t
                );
                messages.send(player, MessageKey.ERROR_NOT_FOUND);
            }
            });
        } catch (final Throwable t) {
            if (playerId != null) {
                inFlightWarps.remove(playerId);
            }
            if (!regionTaskEntered.get()) {
                plugin.getSLF4JLogger().error(
                        "Failed to schedule warp landing resolution for player {} to {}",
                        player.getName(),
                        destination.id(),
                        t
                );
                messages.send(player, MessageKey.ERROR_NOT_FOUND);
            }
        }
    }

    /**
     * Returns whether the warp is a Hub-to-child-network warp ({@code hub -> network}) (#86).
     */
    public boolean isHubToNetworkWarp(final @Nullable Aetheryte source, final Aetheryte destination) {
        if (source == null || source.networkId() != null || destination.networkId() == null) {
            return false;
        }
        final @Nullable AetheryteNetwork destNetwork = networkFor(destination);
        return destNetwork != null && source.id().equals(destNetwork.hubAetheryteId());
    }

    /**
     * Resolves concrete warp casting settings for {@code source -> destination}, applying
     * {@code warp.hub-to-network-cast} overrides (variation -> global) with fallback to normal
     * {@code warp.cast} (variation -> global) when warping {@code hub -> network} (#65, #86).
     */
    public CastSection.Resolved resolveWarpCast(final @Nullable Aetheryte source, final Aetheryte destination) {
        final CastSection rawGlobalCast = globalCastSupplier.get();
        final CastSection globalCast = rawGlobalCast != null ? rawGlobalCast : CastSection.defaults();
        if (source == null) {
            return globalCast.resolveGlobal();
        }
        final AetheryteVariation sourceVariation = variationRegistry.getOrDefault(source.variation());
        final CastSection.Resolved normalResolved = sourceVariation.warp().cast().resolve(globalCast);
        if (!isHubToNetworkWarp(source, destination)) {
            return normalResolved;
        }
        final CastSection rawGlobalHubCast = globalHubToNetworkCastSupplier.get();
        final CastSection globalHubCast = rawGlobalHubCast != null ? rawGlobalHubCast : CastSection.inherit();
        final CastSection.Resolved withGlobalHub = globalHubCast.resolve(normalResolved);
        return sourceVariation.warp().hubToNetworkCast().resolve(withGlobalHub);
    }

    private void startWarpCast(
            final Player player,
            final @Nullable UUID playerId,
            final @Nullable Aetheryte source,
            final Aetheryte destination,
            final World targetWorld,
            final Location destinationLoc,
            final CastSection.Resolved castSettings
    ) {
        if (!player.isOnline() || player.isDead()) {
            if (playerId != null) {
                inFlightWarps.remove(playerId);
            }
            return;
        }
        if (source != null && !isWithinReach(player, source)) {
            if (playerId != null) {
                inFlightWarps.remove(playerId);
            }
            messages.send(player, MessageKey.ERROR_TOO_FAR);
            soundService.playError(player, source.variation());
            return;
        }

        final ActiveCastSession session = new ActiveCastSession(
                player,
                playerId,
                source,
                destination,
                targetWorld,
                destinationLoc,
                castSettings,
                new AtomicInteger(castSettings.ticks()),
                new AtomicBoolean(false),
                new AtomicBoolean(false),
                new AtomicReference<>(null)
        );
        if (playerId != null) {
            activeCasts.put(playerId, session);
        }
        if (castSettings.immobilize()) {
            castImmobilizeService.immobilize(player);
            if (session.cancelled.get()) {
                castImmobilizeService.release(player);
                return;
            }
        }
        if (session.cancelled.get()) {
            return;
        }

        modelService.playPlayerAnimation(
                player,
                castSettings.playerModel(),
                castSettings.castAnimation(),
                AetheryteModelService.PlayerAnimationMode.HOLD_ON_LAST
        );
        if (session.cancelled.get()) {
            modelService.stopPlayerAnimation(player);
            if (castSettings.immobilize()) {
                castImmobilizeService.release(player);
            }
            return;
        }
        player.sendMessage(messages.get(
                player,
                MessageKey.WARP_CAST_STARTED,
                Placeholder.unparsed("name", destination.name()),
                Placeholder.unparsed("seconds", formatCastSeconds(castSettings.ticks()))
        ));
        sendCastActionBar(player, destination.name(), castSettings.ticks(), castSettings.ticks());
        final String castVariation = source != null ? source.variation() : destination.variation();
        soundService.playToPlayer(player, SoundEventType.WARP_CAST_START, castVariation);

        final ScheduledTask castTask = player.getScheduler().runAtFixedRate(
                plugin,
                task -> tickWarpCast(session, task),
                () -> {
                    if (session.cancelled.compareAndSet(false, true)) {
                        if (playerId != null) {
                            activeCasts.remove(playerId, session);
                            inFlightWarps.remove(playerId);
                        }
                        modelService.stopPlayerAnimation(player);
                        if (session.castSettings.immobilize()) {
                            castImmobilizeService.release(player);
                        }
                    }
                },
                1L,
                1L
        );
        if (castTask == null) {
            if (session.cancelled.compareAndSet(false, true)) {
                if (playerId != null) {
                    activeCasts.remove(playerId, session);
                    inFlightWarps.remove(playerId);
                }
                modelService.stopPlayerAnimation(player);
                if (session.castSettings.immobilize()) {
                    castImmobilizeService.release(player);
                }
            }
            return;
        }
        session.taskRef.set(castTask);
        if (session.cancelled.get()) {
            castTask.cancel();
        }
    }

    private void tickWarpCast(final ActiveCastSession session, final ScheduledTask task) {
        if (session.cancelled.get() || session.completed.get()) {
            task.cancel();
            return;
        }
        final Player player = session.player;
        if (!player.isOnline()) {
            cancelCast(player, CastCancelReason.QUIT);
            task.cancel();
            return;
        }
        if (player.isDead()) {
            cancelCast(player, CastCancelReason.DIED);
            task.cancel();
            return;
        }
        if (session.source != null && !isWithinReach(player, session.source)) {
            cancelCast(player, CastCancelReason.OUT_OF_REACH);
            task.cancel();
            return;
        }

        final int remaining = session.remainingTicks.decrementAndGet();
        if (remaining > 0) {
            sendCastActionBar(player, session.destination.name(), remaining, session.castSettings.ticks());
            return;
        }
        sendCastActionBar(player, session.destination.name(), 0, session.castSettings.ticks());

        if (!session.completed.compareAndSet(false, true) || session.cancelled.get()) {
            task.cancel();
            return;
        }
        task.cancel();
        if (session.playerId != null) {
            activeCasts.remove(session.playerId, session);
        }
        modelService.stopPlayerAnimation(player);
        if (session.castSettings.immobilize()) {
            castImmobilizeService.release(player);
        }
        executeWarpTeleport(
                player,
                session.playerId,
                session.source,
                session.destination,
                session.targetWorld,
                session.destinationLoc,
                session.castSettings
        );
    }

    private void executeWarpTeleport(
            final Player player,
            final @Nullable UUID playerId,
            final @Nullable Aetheryte source,
            final Aetheryte destination,
            final World targetWorld,
            final Location destinationLoc,
            final CastSection.Resolved castSettings
    ) {
        final WarpCostEvaluator activeEvaluator = this.costEvaluator;
        final boolean bypassCost = Permissions.canBypassWarpCost(player);
        boolean paid = false;
        try {
            if (source != null && !isWithinReach(player, source)) {
                if (playerId != null) {
                    inFlightWarps.remove(playerId);
                }
                messages.send(player, MessageKey.ERROR_TOO_FAR);
                soundService.playError(player, source.variation());
                return;
            }

            final WarpEvaluation rawEval = activeEvaluator.evaluate(player, source, destination);
            final WarpEvaluation finalEval = evaluateWarpWithRaw(player, source, destination, rawEval);
            if (!finalEval.allowed()) {
                if (playerId != null) {
                    inFlightWarps.remove(playerId);
                }
                final Component reason = finalEval.denyReason() != null
                        ? finalEval.denyReason()
                        : messages.get(player, MessageKey.ERROR_INSUFFICIENT_COST);
                player.sendMessage(messages.errorWarpDenied(player, reason));
                soundService.playError(player, source != null ? source.variation() : destination.variation());
                return;
            }

            final PetsWarpSection.Resolved resolvedPets = resolveEffectivePetsSettings(source);
            final List<Leashable> leashedPets = resolvedPets.enabled()
                    ? PetWarpHelper.findLeashedEntities(player)
                    : List.of();
            if (resolvedPets.enabled()
                    && !leashedPets.isEmpty()
                    && resolvedPets.maxEntities() >= 0
                    && leashedPets.size() > resolvedPets.maxEntities()) {
                if (playerId != null) {
                    inFlightWarps.remove(playerId);
                }
                player.sendMessage(messages.errorWarpDenied(
                        player,
                        messages.errorTooManyPets(player, resolvedPets.maxEntities())
                ));
                soundService.playError(player, source != null ? source.variation() : destination.variation());
                return;
            }

            if (!bypassCost) {
                paid = activeEvaluator.charge(player, source, destination);
                if (!paid) {
                    final List<CostItemQuote> unrefunded = activeEvaluator.popFailedChargeUnrefunded(player, destination);
                    if (!unrefunded.isEmpty()) {
                        recordPendingRefund(player.getUniqueId(), unrefunded);
                        plugin.getSLF4JLogger().warn(
                                "Warp charge rollback partially failed for player {}. Queued {} unrefunded item(s) for next login.",
                                player.getUniqueId(),
                                unrefunded.size()
                        );
                    }
                    if (playerId != null) {
                        inFlightWarps.remove(playerId);
                    }
                    player.sendMessage(messages.errorWarpDenied(player, messages.get(player, MessageKey.ERROR_INSUFFICIENT_COST)));
                    soundService.playError(player, source != null ? source.variation() : destination.variation());
                    return;
                }
            } else {
                paid = true;
            }

            final List<Component> warpBypassReasons = collectWarpBypassReasons(player, source, destination, rawEval, bypassCost);

            final String departVariation = source != null ? source.variation() : destination.variation();
            if (source != null) {
                modelService.triggerAnimation(source.id(), ModelAnimationTrigger.ON_WARP_DEPART);
                soundService.playAtLocation(
                        source.markerLocation(player.getWorld()),
                        SoundEventType.WARP_DEPART,
                        departVariation
                );
            } else {
                final Location departLoc = player.getLocation();
                if (departLoc != null) {
                    soundService.playAtLocation(departLoc, SoundEventType.WARP_DEPART, departVariation);
                }
            }
            final CompletableFuture<List<Leashable>> detachFuture = PetWarpHelper.detachLeashedEntities(
                    plugin,
                    player,
                    leashedPets
            );
            if (detachFuture.isDone()) {
                final List<Leashable> detachedPets = detachFuture.getNow(List.of());
                dispatchWarpTeleport(
                        player,
                        playerId,
                        source,
                        destination,
                        targetWorld,
                        destinationLoc,
                        castSettings,
                        activeEvaluator,
                        bypassCost,
                        warpBypassReasons,
                        detachedPets
                );
            } else {
                final boolean paidFlag = paid;
                final var _ =
                        detachFuture.whenComplete((detachedPets, detachEx) -> {
                    final List<Leashable> safePets = (detachEx == null && detachedPets != null)
                            ? detachedPets
                            : List.of();
                    final ScheduledTask scheduled = player.getScheduler().run(plugin, task -> dispatchWarpTeleport(
                            player,
                            playerId,
                            source,
                            destination,
                            targetWorld,
                            destinationLoc,
                            castSettings,
                            activeEvaluator,
                            bypassCost,
                            warpBypassReasons,
                            safePets
                    ), () -> {
                        if (playerId != null) {
                            inFlightWarps.remove(playerId);
                        }
                        PetWarpHelper.scheduleReattachAll(plugin, safePets, player);
                        if (paidFlag) {
                            handleWarpFailure(player, source, destination, activeEvaluator, bypassCost, MessageKey.ERROR_NOT_FOUND);
                        }
                    });
                    if (scheduled == null) {
                        if (playerId != null) {
                            inFlightWarps.remove(playerId);
                        }
                        PetWarpHelper.scheduleReattachAll(plugin, safePets, player);
                        if (paidFlag) {
                            handleWarpFailure(player, source, destination, activeEvaluator, bypassCost, MessageKey.ERROR_NOT_FOUND);
                        }
                    }
                });
            }
        } catch (final Throwable t) {
            if (playerId != null) {
                inFlightWarps.remove(playerId);
            }
            plugin.getSLF4JLogger().error(
                    "Unexpected error during warp charge or execution for player {} to {}",
                    player.getName(),
                    destination.id(),
                    t
            );
            if (paid) {
                handleWarpFailure(player, source, destination, activeEvaluator, bypassCost, MessageKey.ERROR_NOT_FOUND);
            } else {
                messages.send(player, MessageKey.ERROR_NOT_FOUND);
            }
        }
    }

    private void dispatchWarpTeleport(
            final Player player,
            final @Nullable UUID playerId,
            final @Nullable Aetheryte source,
            final Aetheryte destination,
            final World targetWorld,
            final Location destinationLoc,
            final CastSection.Resolved castSettings,
            final WarpCostEvaluator activeEvaluator,
            final boolean bypassCost,
            final List<Component> warpBypassReasons,
            final List<Leashable> detachedPets
    ) {
        boolean petsDispatched = false;
        try {
            final CompletableFuture<Boolean> playerTeleportFuture = player.teleportAsync(destinationLoc);
            PetWarpHelper.teleportAndReattachPets(plugin, player, destinationLoc, detachedPets, playerTeleportFuture);
            petsDispatched = true;
            final CompletableFuture<Void> unused = playerTeleportFuture.thenAccept(success -> {
                if (playerId != null) {
                    inFlightWarps.remove(playerId);
                }
                if (Boolean.TRUE.equals(success)) {
                    if (!bypassCost) {
                        final List<CostItemQuote> peeked = activeEvaluator.peekPendingCharge(player, destination);
                        final List<CostItemQuote> chargedItems = !peeked.isEmpty()
                                ? peeked
                                : activeEvaluator.popPendingCharge(player, destination);
                        activeEvaluator.commit(player, source, destination);
                        final CostQuote paidQuote = new CostQuote(chargedItems);
                        if (!paidQuote.isFree()) {
                            final Component paidDisplay = CostFormatter.format(player, paidQuote, this.economyProvider, messages, true);
                            player.sendMessage(messages.get(player, MessageKey.WARP_COST_PAID, Placeholder.component("cost", paidDisplay)));
                        }
                    }
                    modelService.triggerAnimation(destination.id(), ModelAnimationTrigger.ON_WARP_ARRIVE);
                    player.sendMessage(messages.warpedTo(player, destination));
                    if (!warpBypassReasons.isEmpty()) {
                        player.sendMessage(messages.bypassNotice(player, warpBypassReasons));
                    }
                    player.getScheduler().run(plugin, postTask -> {
                        soundService.playAtLocation(destinationLoc, SoundEventType.WARP_ARRIVE, destination.variation());
                        refreshPlayerVisuals(player, targetWorld);
                        modelService.playPlayerAnimation(
                                player,
                                castSettings.playerModel(),
                                castSettings.arriveAnimation(),
                                AetheryteModelService.PlayerAnimationMode.PLAY_ONCE
                        );
                    }, null);
                } else {
                    handleWarpFailure(player, source, destination, activeEvaluator, bypassCost, MessageKey.ERROR_DESTINATION_UNSAFE);
                }
            }).exceptionally(ex -> {
                if (playerId != null) {
                    inFlightWarps.remove(playerId);
                }
                plugin.getSLF4JLogger().warn(
                        "Failed to teleport player {} to aetheryte {}",
                        player.getName(),
                        destination.id(),
                        ex
                );
                handleWarpFailure(player, source, destination, activeEvaluator, bypassCost, MessageKey.ERROR_NOT_FOUND);
                return null;
            });
            if (unused.isCancelled()) {
                if (playerId != null) {
                    inFlightWarps.remove(playerId);
                }
                handleWarpFailure(player, source, destination, activeEvaluator, bypassCost, MessageKey.ERROR_NOT_FOUND);
            }
        } catch (final Throwable t) {
            if (playerId != null) {
                inFlightWarps.remove(playerId);
            }
            if (!petsDispatched && !detachedPets.isEmpty()) {
                PetWarpHelper.scheduleReattachAll(plugin, detachedPets, player);
            }
            plugin.getSLF4JLogger().error(
                    "Unexpected error during warp teleport for player {} to {}",
                    player.getName(),
                    destination.id(),
                    t
            );
            handleWarpFailure(player, source, destination, activeEvaluator, bypassCost, MessageKey.ERROR_NOT_FOUND);
        }
    }

    private static final int CAST_BAR_SEGMENTS = 16;

    private void sendCastActionBar(
            final Player player,
            final String destinationName,
            final int remainingTicks,
            final int totalTicks
    ) {
        player.sendActionBar(messages.get(
                player,
                MessageKey.WARP_CAST_PROGRESS,
                Placeholder.unparsed("name", destinationName),
                Placeholder.component("bar", buildCastBar(remainingTicks, totalTicks)),
                Placeholder.unparsed("seconds", formatCastSeconds(remainingTicks))
        ));
    }

    static Component buildCastBar(final int remainingTicks, final int totalTicks) {
        final int safeTotal = Math.max(1, totalTicks);
        final int elapsed = Math.max(0, Math.min(safeTotal, safeTotal - remainingTicks));
        final int filled = Math.max(0, Math.min(
                CAST_BAR_SEGMENTS,
                (int) Math.round(((double) elapsed / safeTotal) * CAST_BAR_SEGMENTS)
        ));
        final int empty = CAST_BAR_SEGMENTS - filled;
        return Component.text("[", NamedTextColor.GRAY)
                .append(Component.text("█".repeat(filled), NamedTextColor.AQUA))
                .append(Component.text("░".repeat(empty), NamedTextColor.DARK_GRAY))
                .append(Component.text("]", NamedTextColor.GRAY));
    }

    private static String formatCastSeconds(final int ticks) {
        return String.format(Locale.ROOT, "%.1f", Math.max(0, ticks) / 20.0);
    }

    private void handleWarpFailure(
            final Player player,
            final @Nullable Aetheryte source,
            final Aetheryte destination,
            final WarpCostEvaluator evaluator,
            final boolean bypassCost,
            final MessageKey errorKey
    ) {
        final UUID playerId = player.getUniqueId();
        if (playerId != null) {
            inFlightWarps.remove(playerId);
        }
        final ScheduledTask task = player.getScheduler().run(plugin, t -> {
            if (!bypassCost) {
                final boolean refunded = evaluator.refund(player, source, destination);
                if (!refunded) {
                    final List<CostItemQuote> unrefunded = evaluator.popPendingCharge(player, destination);
                    if (!unrefunded.isEmpty()) {
                        recordPendingRefund(player.getUniqueId(), unrefunded);
                        plugin.getSLF4JLogger().warn("Warp refund failed for player {}. Queued for next login.", player.getUniqueId());
                    }
                }
            }
            messages.send(player, errorKey);
            soundService.playError(player, destination.variation());
        }, () -> {
            if (!bypassCost) {
                final List<CostItemQuote> unrefunded = evaluator.popPendingCharge(player, destination);
                if (!unrefunded.isEmpty()) {
                    recordPendingRefund(player.getUniqueId(), unrefunded);
                    plugin.getSLF4JLogger().warn(
                            "Player {} disconnected before warp refund could execute. Queued for next login.",
                            player.getUniqueId());
                }
            }
        });

        if (task == null && !bypassCost) {
            final List<CostItemQuote> unrefunded = evaluator.popPendingCharge(player, destination);
            if (!unrefunded.isEmpty()) {
                recordPendingRefund(player.getUniqueId(), unrefunded);
                plugin.getSLF4JLogger().warn(
                        "Could not schedule warp refund for player {}. Queued for next login.",
                        player.getUniqueId());
            }
        }
    }

    /**
     * Checks whether the given block is air or replaceable (excluding liquid blocks).
     */
    public static boolean isReplaceableBlock(final Block block) {
        return ClearanceChecker.isReplaceableBlock(block);
    }

    /**
     * Resolves a safe landing location for the given Aetheryte coordinates at radius 0.
     */
    public static Optional<Location> resolveSafeLanding(
            final World world,
            final int blockX,
            final int blockY,
            final int blockZ,
            final float yaw,
            final float pitch
    ) {
        return LandingResolver.resolveForVariation(
                world,
                blockX,
                blockY,
                blockZ,
                yaw,
                pitch,
                AetheryteVariation.defaultVariation()
        );
    }

    /**
     * Verifies whether the Aetheryte coordinates have a valid safe landing position.
     */
    public static boolean isSafeLanding(final World world, final int blockX, final int blockY, final int blockZ) {
        return resolveSafeLanding(world, blockX, blockY, blockZ, 0.0f, 0.0f).isPresent();
    }

    /**
     * Consumes a single Aetheryte creation item of the specified variation from the player's hands or storage contents.
     */
    private static boolean consumeOneAetheryteItem(final PlayerInventory inventory, final String variationId) {
        final ItemStack mainHand = inventory.getItemInMainHand();
        if (AetheryteItemFactory.isAetheryteItemOfVariation(mainHand, variationId)) {
            mainHand.setAmount(mainHand.getAmount() - 1);
            return true;
        }
        final ItemStack offHand = inventory.getItemInOffHand();
        if (AetheryteItemFactory.isAetheryteItemOfVariation(offHand, variationId)) {
            offHand.setAmount(offHand.getAmount() - 1);
            return true;
        }
        final @Nullable ItemStack @Nullable [] contents = inventory.getStorageContents();
        if (contents == null) {
            return false;
        }
        for (int i = 0; i < contents.length; i++) {
            final @Nullable ItemStack slot = contents[i];
            if (slot != null && AetheryteItemFactory.isAetheryteItemOfVariation(slot, variationId)) {
                slot.setAmount(slot.getAmount() - 1);
                inventory.setItem(i, slot.getAmount() > 0 ? slot : null);
                return true;
            }
        }
        return false;
    }

    /**
     * Returns one Aetheryte creation item of the specified variation to the player's inventory,
     * or drops it at the fallback location.
     */
    private void refundItemToPlayer(
            final Player player,
            final Location fallbackDropLocation,
            final String variationId
    ) {
        try {
            final AetheryteVariation variation = variationRegistry.getOrDefault(variationId);
            final ItemStack item = AetheryteItemFactory.createItem(variationId, variation, 1, messages);
            final boolean scheduled = player.getScheduler().run(plugin, task -> {
                final Map<Integer, ItemStack> leftover = player.getInventory().addItem(item);
                if (!leftover.isEmpty()) {
                    final Location pLoc = player.getLocation();
                    final World dropWorld = pLoc != null && pLoc.getWorld() != null ? pLoc.getWorld() : player.getWorld();
                    final Location dropLoc = pLoc != null ? pLoc : fallbackDropLocation;
                    for (final ItemStack remaining : leftover.values()) {
                        dropWorld.dropItemNaturally(dropLoc, remaining);
                    }
                }
            }, () -> Bukkit.getRegionScheduler().execute(plugin, fallbackDropLocation, () -> {
                final World world = fallbackDropLocation.getWorld();
                if (world != null) {
                    world.dropItemNaturally(fallbackDropLocation, item);
                }
            })) != null;
            if (!scheduled) {
                Bukkit.getRegionScheduler().execute(plugin, fallbackDropLocation, () -> {
                    final World world = fallbackDropLocation.getWorld();
                    if (world != null) {
                        world.dropItemNaturally(fallbackDropLocation, item);
                    }
                });
            }
        } catch (final Throwable t) {
            plugin.getSLF4JLogger().warn("Failed to refund Aetheryte item to player {} for variation {}", player.getName(), variationId, t);
        }
    }

    /**
     * Collects a localized warp-cost bypass reason summary for the warp root dialog when at least one
     * reachable destination has a non-free warp cost bypassed via {@link Permissions#BYPASS_COST_WARP} (#69).
     */
    public Optional<Component> collectRootWarpCostBypassReason(
            final Player player,
            final @Nullable Aetheryte source,
            final List<Aetheryte> reachableDestinations
    ) {
        if (!Permissions.canBypassWarpCost(player) || !canUse(player) || reachableDestinations.isEmpty()) {
            return Optional.empty();
        }
        final DimensionRoutesConfig dimensions = dimensionConfig();
        final boolean bypassDimension = Permissions.canBypassDimension(player);
        final Map<UUID, String> worldNameCache = new LinkedHashMap<>();
        final String plainFree = messages.freeCostPlain(player);
        final Map<String, Component> distinctCosts = new LinkedHashMap<>(4);
        costEvaluator.evaluateBatchUntil(player, source, reachableDestinations, (dest, rawEval) -> {
            if (!bypassDimension) {
                final String destWorldName = worldNameCache.computeIfAbsent(
                        dest.worldId(),
                        id -> resolveWorldName(id, dest.worldName())
                );
                if (!dimensions.isUseAllowed(destWorldName)) {
                    return true;
                }
            }
            if (!rawEval.allowed() && rawEval.denyReasonCode() != WarpEvaluation.DenyReason.INSUFFICIENT_COST) {
                return true;
            }
            final String plain = PlainTextComponentSerializer.plainText().serialize(rawEval.costDisplay());
            if (!plain.isBlank() && !plain.equals(plainFree)) {
                distinctCosts.putIfAbsent(plain, rawEval.costDisplay());
                if (distinctCosts.size() >= 3) {
                    return false;
                }
            }
            return true;
        });
        if (distinctCosts.isEmpty()) {
            return Optional.empty();
        }
        final Component costSummary;
        if (distinctCosts.size() == 1) {
            costSummary = distinctCosts.values().iterator().next();
        } else {
            final List<Component> preview = distinctCosts.values().stream().limit(2).toList();
            Component joined = Component.join(
                    net.kyori.adventure.text.JoinConfiguration.separator(messages.get(player, MessageKey.BYPASS_SEPARATOR)),
                    preview
            );
            if (distinctCosts.size() > 2) {
                joined = joined.append(Component.text(" ..."));
            }
            costSummary = joined;
        }
        return Optional.of(messages.bypassReasonCostWarp(player, costSummary));
    }

    /**
     * Collects localized dimension-usage bypass reasons applicable when warping from {@code source}
     * to {@code destination} (#69).
     */
    public List<Component> collectDestinationDimensionBypassReasons(
            final Player player,
            final @Nullable Aetheryte source,
            final Aetheryte destination
    ) {
        final List<Component> reasons = new ArrayList<>(2);
        appendWarpDimensionBypassReasons(player, source, destination, reasons);
        return reasons;
    }

    /**
     * Collects all localized destination bypass reasons (dimension + visibility) shown on warp button tooltips (#24, #69).
     */
    public List<Component> collectDestinationBypassReasons(
            final Player player,
            final @Nullable Aetheryte source,
            final Aetheryte destination
    ) {
        final List<Component> reasons = new ArrayList<>(3);
        appendWarpDimensionBypassReasons(player, source, destination, reasons);
        appendVisibilityBypassReason(player, destination, reasons);
        return reasons;
    }

    private void appendVisibilityBypassReason(
            final Player player,
            final Aetheryte destination,
            final List<Component> reasons
    ) {
        final AetheryteNetwork network = networkFor(destination);
        if (network != null) {
            if (!network.isAccessibleTo(player.getUniqueId(), false)
                    && Permissions.canAccessVisibility(player, player.getUniqueId(), network)) {
                reasons.add(messages.bypassReasonVisibility(player, network.visibility()));
            }
            return;
        }
        if (!destination.isAccessibleTo(player.getUniqueId())
                && Permissions.canAccessVisibility(player, player.getUniqueId(), destination)) {
            reasons.add(messages.bypassReasonVisibility(player, destination.visibility()));
        }
    }

    private void appendWarpDimensionBypassReasons(
            final Player player,
            final @Nullable Aetheryte source,
            final Aetheryte destination,
            final List<Component> reasons
    ) {
        if (!Permissions.canBypassDimension(player)) {
            return;
        }
        final @Nullable String sourceWorldName = resolveSourceWorldName(player, source);
        if (sourceWorldName != null && !dimensionConfig().isUseAllowed(sourceWorldName)) {
            reasons.add(messages.bypassReasonDimensionUse(player, resolveDimensionDisplayComponent(sourceWorldName)));
        }
        final String destWorldName = resolveWorldName(destination.worldId(), destination.worldName());
        if (!dimensionConfig().isUseAllowed(destWorldName) && !destWorldName.equals(sourceWorldName)) {
            reasons.add(messages.bypassReasonDimensionUse(player, resolveDimensionDisplayComponent(destWorldName)));
        }
    }

    private boolean isNonFreeCost(
            final Player player,
            final Component costDisplay,
            final @Nullable String cachedPlainFree
    ) {
        final String plainCost = PlainTextComponentSerializer.plainText().serialize(costDisplay);
        if (plainCost.isBlank()) {
            return false;
        }
        final String plainFree = cachedPlainFree != null
                ? cachedPlainFree
                : PlainTextComponentSerializer.plainText().serialize(messages.freeCostLabel(player));
        return !plainCost.equals(plainFree);
    }

    private List<Component> collectWarpBypassReasons(
            final Player player,
            final @Nullable Aetheryte source,
            final Aetheryte destination,
            final WarpEvaluation rawEval,
            final boolean bypassCost
    ) {
        final List<Component> reasons = new ArrayList<>();
        appendWarpDimensionBypassReasons(player, source, destination, reasons);
        appendVisibilityBypassReason(player, destination, reasons);
        if (bypassCost && isNonFreeCost(player, rawEval.costDisplay(), null)) {
            reasons.add(messages.bypassReasonCostWarp(player, rawEval.costDisplay()));
        }
        return reasons;
    }

    /**
     * Refreshes client-side visuals for a player immediately, and optionally schedules 5-tick and 20-tick
     * delayed fallback refreshes when opted in via {@code hologram.delayed-refresh-fallback} (#70).
     */
    public void refreshPlayerVisuals(final Player player, final World world) {
        final UUID worldId = world.getUID();
        refreshPlayerVisualsNow(player, worldId);
        if (!delayedVisualRefreshSupplier.getAsBoolean()) {
            return;
        }
        player.getScheduler().runDelayed(plugin, task -> {
            if (player.getWorld().getUID().equals(worldId)) {
                refreshPlayerVisualsNow(player, worldId);
            }
        }, null, 5L);
        player.getScheduler().runDelayed(plugin, task -> {
            if (player.getWorld().getUID().equals(worldId)) {
                refreshPlayerVisualsNow(player, worldId);
            }
        }, null, 20L);
    }

    private void refreshPlayerVisualsNow(final Player player, final UUID worldId) {
        final List<Aetheryte> visible = collectVisibleAetherytes(registry, player, worldId);
        hologramService.refreshPlayer(player, visible);
        modelService.refreshPlayer(player, visible);
    }

    private static final int ADMIN_LIST_PAGE_SIZE = 10;

    /**
     * Resolves an Aetheryte by exact UUID string or unique lowercase UUID prefix (#74).
     */
    public Optional<Aetheryte> resolveAetheryteById(final @Nullable String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return Optional.empty();
        }
        final String trimmed = rawId.strip();
        final UUID parsed = tryParseUuid(trimmed);
        if (parsed != null) {
            return registry.getById(parsed);
        }
        final String prefix = trimmed.toLowerCase(Locale.ROOT);
        Aetheryte uniqueMatch = null;
        for (final Aetheryte entry : registry.getAll()) {
            if (entry.id().toString().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                if (uniqueMatch != null) {
                    return Optional.empty();
                }
                uniqueMatch = entry;
            }
        }
        return Optional.ofNullable(uniqueMatch);
    }

    /**
     * Resolves a player identity from a player name (exact/cached) or UUID string (#74).
     */
    public Optional<ResolvedPlayer> resolvePlayerIdentity(final @Nullable String nameOrUuid) {
        if (nameOrUuid == null || nameOrUuid.isBlank()) {
            return Optional.empty();
        }
        final String trimmed = nameOrUuid.strip();
        final ResolvedPlayer byName = playerByNameLookup.apply(trimmed);
        if (byName != null) {
            return Optional.of(byName);
        }
        final UUID uuid = tryParseUuid(trimmed);
        if (uuid == null) {
            return Optional.empty();
        }
        String resolvedName = null;
        try {
            if (Bukkit.getServer() != null) {
                final Player online = Bukkit.getPlayer(uuid);
                if (online != null) {
                    resolvedName = online.getName();
                }
            }
        } catch (final Throwable ignored) {
            // Fall back to ownerNameLookup in standalone unit tests
        }
        if (resolvedName == null || resolvedName.isBlank()) {
            resolvedName = ownerNameLookup.apply(uuid);
        }
        final String finalName = (resolvedName != null && !resolvedName.isBlank())
                ? resolvedName
                : uuid.toString().substring(0, 8);
        return Optional.of(new ResolvedPlayer(uuid, finalName));
    }

    /**
     * Lists registered Aetherytes for {@code /clickportals aetheryte list} (#74).
     */
    public void adminListAetherytes(
            final CommandSender sender,
            final @Nullable String worldFilter,
            final @Nullable String ownerFilter,
            final int page
    ) {
        final @Nullable String normWorld = normalizeFilter(worldFilter);
        final @Nullable String normOwner = normalizeFilter(ownerFilter);
        final @Nullable UUID ownerUuidFilter = normOwner != null ? tryParseUuid(normOwner) : null;
        final Map<UUID, String> ownerCache = new LinkedHashMap<>();

        final List<Aetheryte> filtered = registry.getAll().stream()
                .filter(a -> normWorld == null || resolveWorldName(a.worldId(), a.worldName()).equalsIgnoreCase(normWorld))
                .filter(a -> {
                    if (normOwner == null) {
                        return true;
                    }
                    if (ownerUuidFilter != null && a.ownerId().equals(ownerUuidFilter)) {
                        return true;
                    }
                    final String ownerName = resolveOwnerName(a, sender, ownerCache);
                    return ownerName.equalsIgnoreCase(normOwner);
                })
                .sorted(Comparator.comparingLong(Aetheryte::createdAt).thenComparing(Aetheryte::id))
                .toList();

        if (filtered.isEmpty()) {
            messages.send(sender, MessageKey.COMMAND_AETHERYTE_LIST_EMPTY);
            return;
        }
        final int total = filtered.size();
        final int totalPages = Math.max(1, (total + ADMIN_LIST_PAGE_SIZE - 1) / ADMIN_LIST_PAGE_SIZE);
        final int safePage = Math.max(1, Math.min(page, totalPages));
        final int fromIndex = (safePage - 1) * ADMIN_LIST_PAGE_SIZE;
        final int toIndex = Math.min(total, fromIndex + ADMIN_LIST_PAGE_SIZE);

        sender.sendMessage(messages.commandAetheryteListHeader(sender, total, safePage, totalPages));
        for (int i = fromIndex; i < toIndex; i++) {
            final Aetheryte entry = filtered.get(i);
            final String ownerName = resolveOwnerName(entry, sender, ownerCache);
            sender.sendMessage(messages.commandAetheryteListEntry(sender, entry, ownerName));
        }
    }

    /**
     * Displays detailed info about a single Aetheryte for {@code /clickportals aetheryte get} (#74).
     */
    public void adminGetAetheryte(final CommandSender sender, final String rawId) {
        final Optional<Aetheryte> opt = resolveAetheryteById(rawId);
        if (opt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte target = opt.get();
        final @Nullable AetheryteNetwork network = networkFor(target);
        final AetheryteVisibility effectiveVisibility = network != null ? network.visibility() : target.visibility();
        final String networkDisplay;
        if (network != null) {
            networkDisplay = network.name().isEmpty()
                    ? network.id().toString()
                    : network.name() + " (" + network.id() + ")";
        } else if (target.networkId() != null) {
            networkDisplay = target.networkId().toString();
        } else {
            networkDisplay = "none";
        }
        sender.sendMessage(messages.commandAetheryteGetInfo(
                sender,
                target,
                resolveOwnerName(target, sender),
                effectiveVisibility,
                networkDisplay
        ));
    }

    /**
     * Places an Aetheryte directly via command, bypassing limits, costs, cooldowns, distance, and clearance (#74).
     */
    public void adminPlaceAetheryte(
            final CommandSender sender,
            final String variationId,
            final World world,
            final int blockX,
            final int blockY,
            final int blockZ,
            final String rawName,
            final @Nullable String rawOwner,
            final @Nullable AetheryteVisibility visibility,
            final @Nullable String rawNetworkId
    ) {
        final Optional<AetheryteVariation> variationOpt = variationRegistry.find(variationId);
        if (variationOpt.isEmpty()) {
            sender.sendMessage(messages.commandUnknownVariation(sender, variationId));
            return;
        }
        final String normalizedVar = Aetheryte.normalizeVariation(variationId);
        final AetheryteVariation variation = variationOpt.get();

        final Optional<String> validName = sanitizeName(rawName);
        if (validName.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_INVALID_NAME);
            return;
        }
        final String name = validName.get();

        if (registry.getByPosition(world.getUID(), blockX, blockY, blockZ).isPresent()) {
            messages.send(sender, MessageKey.ERROR_ALREADY_EXISTS);
            return;
        }

        final ResolvedPlayer owner = resolveAdminOwner(sender, rawOwner);
        if (owner == null) {
            sender.sendMessage(messages.get(
                    sender,
                    MessageKey.ERROR_PLAYER_NOT_FOUND,
                    Placeholder.unparsed("player", rawOwner != null ? rawOwner.strip() : "")
            ));
            return;
        }

        final AetheryteVisibility requestedVisibility = visibility != null ? visibility : AetheryteVisibility.PUBLIC;
        final @Nullable UUID assignedNetworkId;
        final AetheryteVisibility storedVisibility;

        if (variation.isNetwork()) {
            final @Nullable String trimmedNet = rawNetworkId == null ? null : rawNetworkId.strip();
            if (trimmedNet == null
                    || trimmedNet.isEmpty()
                    || "none".equalsIgnoreCase(trimmedNet)
                    || "new".equalsIgnoreCase(trimmedNet)) {
                messages.send(sender, MessageKey.ERROR_NETWORK_HUB_REQUIRED);
                return;
            }
            final @Nullable UUID parsedNet = resolveAdminNetworkUuidInput(world, trimmedNet);
            if (parsedNet == null) {
                messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            final Optional<AetheryteNetwork> existingNetOpt = registry.getNetworkById(parsedNet);
            if (existingNetOpt.isEmpty() || !existingNetOpt.get().worldId().equals(world.getUID())) {
                messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            final AetheryteNetwork existingNet = existingNetOpt.get();
            if (!hasValidHub(existingNet, world.getUID())) {
                messages.send(sender, MessageKey.ERROR_NETWORK_HUB_REQUIRED);
                return;
            }
            assignedNetworkId = existingNet.id();
            storedVisibility = existingNet.visibility();
        } else {
            assignedNetworkId = null;
            storedVisibility = requestedVisibility;
        }

        runOnRegion(world, blockX, blockZ, () -> {
            if (registry.getByPosition(world.getUID(), blockX, blockY, blockZ).isPresent()) {
                messages.send(sender, MessageKey.ERROR_ALREADY_EXISTS);
                return;
            }
            AetheryteVisibility finalVisibility = storedVisibility;
            if (assignedNetworkId != null) {
                final Optional<AetheryteNetwork> latestNet = registry.getNetworkById(assignedNetworkId);
                if (latestNet.isEmpty() || !latestNet.get().worldId().equals(world.getUID())) {
                    messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                    return;
                }
                if (!hasValidHub(latestNet.get(), world.getUID())) {
                    messages.send(sender, MessageKey.ERROR_NETWORK_HUB_REQUIRED);
                    return;
                }
                finalVisibility = latestNet.get().visibility();
            }
            final long now = System.currentTimeMillis();

            final Aetheryte placed = new Aetheryte(
                    UUID.randomUUID(),
                    name,
                    world.getUID(),
                    world.getName(),
                    blockX,
                    blockY,
                    blockZ,
                    owner.id(),
                    now,
                    normalizedVar,
                    owner.name(),
                    finalVisibility,
                    Set.of(),
                    assignedNetworkId
            );
            registry.register(world, placed);

            final Block originBlock = world.getBlockAt(blockX, blockY, blockZ);
            if (originBlock != null && originBlock.getType() != null && !AetheryteVariation.isAirMaterial(originBlock.getType())) {
                originBlock.setType(Material.AIR, true);
            }
            spawnOrUpdateMarkerEntity(world, placed);
            refreshAllVisualsSafe(world, placed, variation);
            if (assignedNetworkId != null) {
                refreshNetworkMemberHolograms(world, assignedNetworkId);
            }
            sender.sendMessage(messages.commandAetherytePlaced(sender, placed));
        });
    }

    /**
     * Removes an Aetheryte directly via command without dropping an item, refusing Hubs with active child Aetherytes (#74).
     */
    public void adminRemoveAetheryte(final CommandSender sender, final String rawId) {
        adminRemoveAetheryte(sender, rawId, false);
    }

    /**
     * Removes an Aetheryte directly via command without dropping an item (#74, #27).
     * When {@code cascade} is {@code true}, removes all hosted networks and child Aetherytes of a Hub as well.
     */
    public void adminRemoveAetheryte(final CommandSender sender, final String rawId, final boolean cascade) {
        final Optional<Aetheryte> opt = resolveAetheryteById(rawId);
        if (opt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte target = opt.get();
        final @Nullable World world = resolveWorldByIdOrName(target.worldId(), target.worldName());
        if (world == null) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        runOnRegion(world, target.blockX(), target.blockZ(), () -> {
            final Optional<Aetheryte> latestOpt = registry.getById(target.id());
            if (latestOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte latest = latestOpt.get();
            final int childCount = latest.networkId() == null ? registry.countChildAetherytesByHub(latest.id()) : 0;
            if (childCount > 0 && !cascade) {
                final int networkCount = registry.getNetworksByHub(latest.id()).size();
                sender.sendMessage(messages.errorHubHasChildNetworks(sender, latest.name(), networkCount, childCount));
                return;
            }
            if (childCount > 0) {
                final Optional<AetheryteRegistry.HubCascadeRemoval> cascadeOpt =
                        registry.unregisterHubCascade(world, latest.id());
                if (cascadeOpt.isEmpty()) {
                    messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                    return;
                }
                final AetheryteRegistry.HubCascadeRemoval removedCascade = cascadeOpt.get();
                for (final Aetheryte child : removedCascade.removedChildren()) {
                    cleanupChildAetheryteInRegion(world, child);
                }
                cleanupPhysicalAetheryteArtifacts(world, removedCascade.hub());
                sender.sendMessage(messages.aetheryteHubCascadeRemoved(
                        sender,
                        removedCascade.hub().name(),
                        removedCascade.removedNetworks().size(),
                        removedCascade.removedChildren().size()
                ));
                return;
            }
            final Optional<Aetheryte> removedOpt = registry.unregister(world, latest.id());
            if (removedOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte removed = removedOpt.get();
            cleanupPhysicalAetheryteArtifacts(world, removed);
            if (removed.networkId() != null) {
                refreshNetworkMemberHolograms(world, removed.networkId());
            }
            sender.sendMessage(messages.commandAetheryteRemoved(sender, removed));
        });
    }

    /**
     * Updates the display name of an Aetheryte via {@code /clickportals aetheryte set <id> name} (#74).
     */
    public void adminSetName(final CommandSender sender, final String rawId, final String rawName) {
        final Optional<Aetheryte> opt = resolveAetheryteById(rawId);
        if (opt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Optional<String> validName = sanitizeName(rawName);
        if (validName.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_INVALID_NAME);
            return;
        }
        final String newName = validName.get();
        final Aetheryte target = opt.get();
        final @Nullable World world = resolveWorldByIdOrName(target.worldId(), target.worldName());
        if (world == null) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        runOnRegion(world, target.blockX(), target.blockZ(), () -> {
            final AtomicReference<@Nullable String> oldNameRef = new AtomicReference<>();
            final Optional<Aetheryte> updatedOpt = registry.update(world, target.id(), existing -> {
                oldNameRef.set(existing.name());
                return existing.withName(newName);
            });
            final @Nullable String oldName = oldNameRef.get();
            if (updatedOpt.isEmpty() || oldName == null) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte updated = updatedOpt.get();
            updateMarkerDataAt(world, updated);
            refreshHologramSafe(updated);
            sender.sendMessage(messages.commandAetheryteSetName(sender, updated, oldName));
        });
    }

    /**
     * Updates the owner of an Aetheryte via {@code /clickportals aetheryte set <id> owner} (#74).
     */
    public void adminSetOwner(final CommandSender sender, final String rawId, final String rawOwner) {
        final Optional<Aetheryte> opt = resolveAetheryteById(rawId);
        if (opt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Optional<ResolvedPlayer> identityOpt = resolvePlayerIdentity(rawOwner);
        if (identityOpt.isEmpty()) {
            sender.sendMessage(messages.get(
                    sender,
                    MessageKey.ERROR_PLAYER_NOT_FOUND,
                    Placeholder.unparsed("player", rawOwner.strip())
            ));
            return;
        }
        final ResolvedPlayer identity = identityOpt.get();
        final Aetheryte target = opt.get();
        final @Nullable World world = resolveWorldByIdOrName(target.worldId(), target.worldName());
        if (world == null) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        runOnRegion(world, target.blockX(), target.blockZ(), () -> {
            final Optional<Aetheryte> updatedOpt = registry.update(
                    world,
                    target.id(),
                    existing -> existing.withOwner(identity.id(), identity.name())
            );
            if (updatedOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte updated = updatedOpt.get();
            updateMarkerDataAt(world, updated);
            refreshHologramSafe(updated);
            sender.sendMessage(messages.commandAetheryteSetOwner(sender, updated, identity.name()));
        });
    }

    /**
     * Changes the variation of an Aetheryte via {@code /clickportals aetheryte set <id> variation} (#74).
     */
    public void adminSetVariation(final CommandSender sender, final String rawId, final String variationId) {
        final Optional<Aetheryte> opt = resolveAetheryteById(rawId);
        if (opt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Optional<AetheryteVariation> variationOpt = variationRegistry.find(variationId);
        if (variationOpt.isEmpty()) {
            sender.sendMessage(messages.commandUnknownVariation(sender, variationId));
            return;
        }
        final String normalizedVar = Aetheryte.normalizeVariation(variationId);
        final AetheryteVariation variation = variationOpt.get();
        final Aetheryte target = opt.get();
        final @Nullable World world = resolveWorldByIdOrName(target.worldId(), target.worldName());
        if (world == null) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        runOnRegion(world, target.blockX(), target.blockZ(), () -> {
            final Optional<Aetheryte> latestOpt = registry.getById(target.id());
            if (latestOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte latest = latestOpt.get();
            final @Nullable UUID oldNetId = latest.networkId();
            if (oldNetId == null) {
                final List<AetheryteNetwork> hosted = registry.getNetworksByHub(latest.id());
                if (!hosted.isEmpty() && !variation.canBeNetworkHub()) {
                    sender.sendMessage(messages.errorHubHasNetworks(sender, latest.name(), hosted.size()));
                    return;
                }
                if (variation.isNetwork()) {
                    messages.send(sender, MessageKey.ERROR_VARIATION_REQUIRES_HUB_NETWORK);
                    return;
                }
            }
            final @Nullable UUID targetNetId = variation.isNetwork() ? oldNetId : null;

            final Optional<Aetheryte> updatedOpt = registry.update(
                    world,
                    latest.id(),
                    existing -> existing.withVariation(normalizedVar).withNetworkId(targetNetId)
            );
            if (updatedOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            if (!variation.isNetwork() && oldNetId != null) {
                cleanupOrRefreshOldNetwork(world, oldNetId);
            }
            final Aetheryte updated = updatedOpt.get();
            updateMarkerDataAt(world, updated);
            refreshAllVisualsSafe(world, updated, variation);
            sender.sendMessage(messages.commandAetheryteSetVariation(sender, updated, normalizedVar));
        });
    }

    /**
     * Moves an Aetheryte to a new world/location via {@code /clickportals aetheryte set <id> location} (#74).
     */
    public void adminSetLocation(
            final CommandSender sender,
            final String rawId,
            final World targetWorld,
            final int blockX,
            final int blockY,
            final int blockZ
    ) {
        final Optional<Aetheryte> opt = resolveAetheryteById(rawId);
        if (opt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte target = opt.get();
        if (!targetWorld.getUID().equals(target.worldId()) && hasWorldScopedNetworkBinding(target)) {
            sender.sendMessage(messages.commandAetheryteCrossWorldNetworkBlocked(sender, target.name()));
            return;
        }
        final Optional<Aetheryte> occupant = registry.getByPosition(targetWorld.getUID(), blockX, blockY, blockZ);
        if (occupant.isPresent() && !occupant.get().id().equals(target.id())) {
            messages.send(sender, MessageKey.ERROR_ALREADY_EXISTS);
            return;
        }
        final @Nullable World oldWorld = resolveWorldByIdOrName(target.worldId(), target.worldName());
        final Runnable applyDestinationMove = () -> runOnRegion(targetWorld, blockX, blockZ, () -> {
            final Optional<Aetheryte> latestOpt = registry.getById(target.id());
            if (latestOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Optional<Aetheryte> latestOccupant = registry.getByPosition(targetWorld.getUID(), blockX, blockY, blockZ);
            if (latestOccupant.isPresent() && !latestOccupant.get().id().equals(target.id())) {
                messages.send(sender, MessageKey.ERROR_ALREADY_EXISTS);
                return;
            }
            final Aetheryte latest = latestOpt.get();
            final boolean crossWorld = !targetWorld.getUID().equals(latest.worldId());
            if (crossWorld && hasWorldScopedNetworkBinding(latest)) {
                sender.sendMessage(messages.commandAetheryteCrossWorldNetworkBlocked(sender, latest.name()));
                return;
            }
            final AetheryteVariation variation = variationRegistry.getOrDefault(latest.variation());

            final Optional<Aetheryte> updatedOpt = registry.update(
                    targetWorld,
                    latest.id(),
                    existing -> existing.withLocation(targetWorld.getUID(), targetWorld.getName(), blockX, blockY, blockZ)
            );
            if (updatedOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            if (crossWorld && oldWorld != null) {
                registry.saveWorld(oldWorld);
            }
            final Aetheryte updated = updatedOpt.get();
            spawnOrUpdateMarkerEntity(targetWorld, updated);
            refreshAllVisualsSafe(targetWorld, updated, variation);
            sender.sendMessage(messages.commandAetheryteSetLocation(sender, updated));
        });

        if (oldWorld != null) {
            runOnRegion(oldWorld, target.blockX(), target.blockZ(), () -> {
                removeMarkerEntitiesAt(oldWorld, target);
                modelService.unregisterAetheryte(target.id());
                hologramService.hideAetheryte(target.id());
                applyDestinationMove.run();
            });
        } else {
            modelService.unregisterAetheryte(target.id());
            hologramService.hideAetheryte(target.id());
            applyDestinationMove.run();
        }
    }

    private boolean hasWorldScopedNetworkBinding(final Aetheryte aetheryte) {
        if (aetheryte.networkId() != null) {
            return true;
        }
        return !registry.getNetworksByHub(aetheryte.id()).isEmpty();
    }

    /**
     * Updates visibility of an Aetheryte (or its network) via {@code /clickportals aetheryte set <id> visibility} (#74).
     */
    public void adminSetVisibility(
            final CommandSender sender,
            final String rawId,
            final AetheryteVisibility visibility
    ) {
        final Optional<Aetheryte> opt = resolveAetheryteById(rawId);
        if (opt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte target = opt.get();
        final @Nullable World world = resolveWorldByIdOrName(target.worldId(), target.worldName());
        if (world == null) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        runOnRegion(world, target.blockX(), target.blockZ(), () -> {
            final Optional<Aetheryte> latestOpt = registry.getById(target.id());
            if (latestOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte latest = latestOpt.get();
            final @Nullable UUID netId = latest.networkId();
            if (netId != null && registry.getNetworkById(netId).isPresent()) {
                final Optional<AetheryteNetwork> updatedNet = registry.updateNetwork(
                        world, netId, net -> net.withVisibility(visibility));
                if (updatedNet.isEmpty()) {
                    messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                    return;
                }
                refreshNetworkMemberHolograms(world, netId);
                final String label = updatedNet.get().name().isEmpty() ? latest.name() : updatedNet.get().name();
                sender.sendMessage(messages.commandAetheryteSetVisibility(sender, label, visibility));
                return;
            }
            final Optional<Aetheryte> updatedOpt = registry.update(
                    world, latest.id(), existing -> existing.withVisibility(visibility));
            if (updatedOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte updated = updatedOpt.get();
            updateMarkerDataAt(world, updated);
            refreshHologramSafe(updated);
            sender.sendMessage(messages.commandAetheryteSetVisibility(sender, updated.name(), visibility));
        });
    }

    /**
     * Reassigns or detaches an Aetheryte's network via {@code /clickportals aetheryte set <id> network} (#74).
     */
    public void adminSetNetwork(final CommandSender sender, final String rawId, final String rawNetworkId) {
        final Optional<Aetheryte> opt = resolveAetheryteById(rawId);
        if (opt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte target = opt.get();
        final AetheryteVariation variation = variationRegistry.getOrDefault(target.variation());
        if (!variation.isNetwork()) {
            sender.sendMessage(messages.commandAetheryteNetworkVariationRequired(sender, target.variation()));
            return;
        }
        final @Nullable World world = resolveWorldByIdOrName(target.worldId(), target.worldName());
        if (world == null) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }

        final String trimmed = rawNetworkId.strip();
        final boolean detach = "none".equalsIgnoreCase(trimmed) || "null".equalsIgnoreCase(trimmed);
        final @Nullable UUID targetNetId;
        if (detach) {
            targetNetId = null;
        } else if ("new".equalsIgnoreCase(trimmed)) {
            messages.send(sender, MessageKey.ERROR_NETWORK_HUB_REQUIRED);
            return;
        } else {
            targetNetId = resolveAdminNetworkUuidInput(world, trimmed);
            if (targetNetId == null) {
                messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            final Optional<AetheryteNetwork> targetNetOpt = registry.getNetworkById(targetNetId)
                    .filter(net -> net.worldId().equals(world.getUID()));
            if (targetNetOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            if (!hasValidHub(targetNetOpt.get(), world.getUID())) {
                messages.send(sender, MessageKey.ERROR_NETWORK_HUB_REQUIRED);
                return;
            }
        }

        runOnRegion(world, target.blockX(), target.blockZ(), () -> {
            final Optional<Aetheryte> latestOpt = registry.getById(target.id());
            if (latestOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte latest = latestOpt.get();
            final @Nullable UUID oldNetId = latest.networkId();
            final AetheryteVisibility nextVisibility;
            if (targetNetId == null) {
                nextVisibility = latest.visibility();
            } else {
                final Optional<AetheryteNetwork> existingNetOpt = registry.getNetworkById(targetNetId);
                if (existingNetOpt.isEmpty() || !existingNetOpt.get().worldId().equals(world.getUID())) {
                    messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                    return;
                }
                if (!hasValidHub(existingNetOpt.get(), world.getUID())) {
                    messages.send(sender, MessageKey.ERROR_NETWORK_HUB_REQUIRED);
                    return;
                }
                nextVisibility = existingNetOpt.get().visibility();
            }

            final Optional<Aetheryte> updatedOpt = registry.update(
                    world,
                    latest.id(),
                    existing -> existing.withNetworkId(targetNetId).withVisibility(nextVisibility)
            );
            if (updatedOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte updated = updatedOpt.get();
            updateMarkerDataAt(world, updated);
            if (oldNetId != null && !oldNetId.equals(targetNetId)) {
                cleanupOrRefreshOldNetwork(world, oldNetId);
            }
            if (targetNetId != null) {
                refreshNetworkMemberHolograms(world, targetNetId);
            } else {
                refreshHologramSafe(updated);
            }
            sender.sendMessage(messages.commandAetheryteSetNetwork(
                    sender,
                    updated,
                    targetNetId != null ? targetNetId.toString() : "none"
            ));
        });
    }

    /**
     * Lists networks for {@code /clickportals aetheryte network list} (#74).
     */
    public void adminListNetworks(
            final CommandSender sender,
            final @Nullable String worldFilter,
            final @Nullable String ownerFilter,
            final int page
    ) {
        final @Nullable String normWorld = normalizeFilter(worldFilter);
        final @Nullable String normOwner = normalizeFilter(ownerFilter);
        final @Nullable UUID ownerUuidFilter = normOwner != null ? tryParseUuid(normOwner) : null;
        final Map<UUID, String> ownerCache = new LinkedHashMap<>();

        final List<AetheryteNetwork> filtered = registry.getAllNetworks().stream()
                .filter(net -> normWorld == null || resolveWorldName(net.worldId(), net.worldName()).equalsIgnoreCase(normWorld))
                .filter(net -> {
                    if (normOwner == null) {
                        return true;
                    }
                    if (ownerUuidFilter != null && net.ownerId().equals(ownerUuidFilter)) {
                        return true;
                    }
                    return resolveNetworkOwnerName(net, sender, ownerCache).equalsIgnoreCase(normOwner);
                })
                .sorted(Comparator.comparingLong(AetheryteNetwork::createdAt).thenComparing(AetheryteNetwork::id))
                .toList();

        if (filtered.isEmpty()) {
            messages.send(sender, MessageKey.COMMAND_AETHERYTE_NETWORK_LIST_EMPTY);
            return;
        }
        final int total = filtered.size();
        final int totalPages = Math.max(1, (total + ADMIN_LIST_PAGE_SIZE - 1) / ADMIN_LIST_PAGE_SIZE);
        final int safePage = Math.max(1, Math.min(page, totalPages));
        final int fromIndex = (safePage - 1) * ADMIN_LIST_PAGE_SIZE;
        final int toIndex = Math.min(total, fromIndex + ADMIN_LIST_PAGE_SIZE);

        sender.sendMessage(messages.commandAetheryteNetworkListHeader(sender, total, safePage, totalPages));
        for (int i = fromIndex; i < toIndex; i++) {
            final AetheryteNetwork net = filtered.get(i);
            final String ownerName = resolveNetworkOwnerName(net, sender, ownerCache);
            final int childCount = registry.getChildAetherytesInNetwork(net.id()).size();
            sender.sendMessage(messages.commandAetheryteNetworkListEntry(
                    sender, net, resolveNetworkHubShortDisplay(net), childCount, ownerName));
        }
    }

    /**
     * Displays details of a network for {@code /clickportals aetheryte network get} (#74).
     */
    public void adminGetNetwork(final CommandSender sender, final String rawNetworkId) {
        final Optional<AetheryteNetwork> opt = resolveAdminNetworkById(rawNetworkId);
        if (opt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final AetheryteNetwork network = opt.get();
        final String ownerName = resolveNetworkOwnerName(network, sender, null);
        final int childCount = registry.getChildAetherytesInNetwork(network.id()).size();
        final String invitedDisplay = network.invitedPlayers().isEmpty()
                ? "none"
                : network.invitedPlayers().stream()
                        .map(uuid -> resolvePlayerNameByUuid(uuid, sender, null))
                        .sorted(String.CASE_INSENSITIVE_ORDER)
                        .collect(java.util.stream.Collectors.joining(", "));
        sender.sendMessage(messages.commandAetheryteNetworkGetInfo(
                sender, network, resolveNetworkHubFullDisplay(network), ownerName, childCount, invitedDisplay));
    }

    /**
     * Creates a Hub-backed network via {@code /clickportals aetheryte network create} (#74).
     */
    public void adminCreateNetwork(
            final CommandSender sender,
            final String rawHubId,
            final String rawName,
            final @Nullable String rawOwner,
            final @Nullable AetheryteVisibility visibility
    ) {
        final Optional<Aetheryte> hubOpt = resolveAetheryteById(rawHubId);
        if (hubOpt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final Aetheryte hub = hubOpt.get();
        final AetheryteVariation hubVariation = variationRegistry.getOrDefault(hub.variation());
        if (hub.networkId() != null || !hubVariation.canBeNetworkHub()) {
            messages.send(sender, MessageKey.ERROR_HUB_NOT_ALLOWED);
            return;
        }
        final Optional<String> validName = sanitizeName(rawName);
        if (validName.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_INVALID_NAME);
            return;
        }
        final ResolvedPlayer owner = resolveAdminOwner(sender, rawOwner);
        if (owner == null) {
            sender.sendMessage(messages.get(
                    sender,
                    MessageKey.ERROR_PLAYER_NOT_FOUND,
                    Placeholder.unparsed("player", rawOwner != null ? rawOwner.strip() : "")
            ));
            return;
        }
        final @Nullable World world = resolveWorldByIdOrName(hub.worldId(), hub.worldName());
        if (world == null) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final String networkName = validName.get();
        final AetheryteVisibility effectiveVisibility = visibility != null ? visibility : AetheryteVisibility.PUBLIC;
        runOnRegion(world, hub.blockX(), hub.blockZ(), () -> {
            final Optional<Aetheryte> latestHubOpt = registry.getById(hub.id());
            if (latestHubOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte latestHub = latestHubOpt.get();
            if (latestHub.networkId() != null || !variationRegistry.getOrDefault(latestHub.variation()).canBeNetworkHub()) {
                messages.send(sender, MessageKey.ERROR_HUB_NOT_ALLOWED);
                return;
            }
            final AetheryteNetwork created = new AetheryteNetwork(
                    UUID.randomUUID(),
                    networkName,
                    world.getUID(),
                    world.getName(),
                    owner.id(),
                    owner.name(),
                    System.currentTimeMillis(),
                    effectiveVisibility,
                    Set.of(),
                    latestHub.id()
            );
            registry.registerNetwork(world, created);
            refreshHologramSafe(latestHub);
            sender.sendMessage(messages.commandAetheryteNetworkCreated(sender, created, latestHub.name()));
        });
    }

    /**
     * Deletes a network via {@code /clickportals aetheryte network delete} (#74).
     */
    public void adminDeleteNetwork(final CommandSender sender, final String rawNetworkId, final boolean cascade) {
        final Optional<AetheryteNetwork> netOpt = resolveAdminNetworkById(rawNetworkId);
        if (netOpt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final AetheryteNetwork network = netOpt.get();
        final @Nullable World world = resolveWorldByIdOrName(network.worldId(), network.worldName());
        if (world == null) {
            messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final @Nullable Aetheryte hub = network.hubAetheryteId() != null
                ? registry.getById(network.hubAetheryteId()).orElse(null)
                : null;
        final int rx = hub != null ? hub.blockX() : 0;
        final int rz = hub != null ? hub.blockZ() : 0;
        runOnRegion(world, rx, rz, () -> {
            final Optional<AetheryteNetwork> latestOpt = registry.getNetworkById(network.id());
            if (latestOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            final AetheryteNetwork latest = latestOpt.get();
            final List<Aetheryte> children = registry.getChildAetherytesInNetwork(latest.id());
            if (!children.isEmpty() && !cascade) {
                sender.sendMessage(messages.errorNetworkHasAetherytes(sender, latest.name(), children.size()));
                return;
            }
            int removedChildren = 0;
            for (final Aetheryte child : children) {
                if (registry.unregister(world, child.id()).isPresent()) {
                    cleanupChildAetheryteInRegion(world, child);
                    removedChildren++;
                }
            }
            registry.unregisterNetwork(world, latest.id());
            if (hub != null) {
                registry.getById(hub.id()).ifPresent(this::refreshHologramSafe);
            }
            sender.sendMessage(messages.commandAetheryteNetworkDeleted(sender, latest, removedChildren));
        });
    }

    /**
     * Renames a network via {@code /clickportals aetheryte network rename} (#74).
     */
    public void adminRenameNetwork(final CommandSender sender, final String rawNetworkId, final String rawName) {
        final Optional<AetheryteNetwork> netOpt = resolveAdminNetworkById(rawNetworkId);
        if (netOpt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final Optional<String> validName = sanitizeName(rawName);
        if (validName.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_INVALID_NAME);
            return;
        }
        final String newName = validName.get();
        final AetheryteNetwork network = netOpt.get();
        final @Nullable World world = resolveWorldByIdOrName(network.worldId(), network.worldName());
        if (world == null) {
            messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        runOnRegion(world, 0, 0, () -> {
            final AtomicReference<@Nullable String> oldNameRef = new AtomicReference<>();
            final Optional<AetheryteNetwork> updatedOpt = registry.updateNetwork(world, network.id(), existing -> {
                oldNameRef.set(existing.name());
                return existing.withName(newName);
            });
            final @Nullable String oldName = oldNameRef.get();
            if (updatedOpt.isEmpty() || oldName == null) {
                messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            refreshNetworkMemberHolograms(world, network.id());
            sender.sendMessage(messages.commandAetheryteNetworkRenamed(sender, updatedOpt.get(), oldName));
        });
    }

    /**
     * Changes a network's owner via {@code /clickportals aetheryte network set <id> owner} (#74).
     */
    public void adminSetNetworkOwner(final CommandSender sender, final String rawNetworkId, final String rawOwner) {
        final Optional<AetheryteNetwork> netOpt = resolveAdminNetworkById(rawNetworkId);
        if (netOpt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final Optional<ResolvedPlayer> identityOpt = resolvePlayerIdentity(rawOwner);
        if (identityOpt.isEmpty()) {
            sender.sendMessage(messages.get(
                    sender,
                    MessageKey.ERROR_PLAYER_NOT_FOUND,
                    Placeholder.unparsed("player", rawOwner.strip())
            ));
            return;
        }
        final ResolvedPlayer identity = identityOpt.get();
        final AetheryteNetwork network = netOpt.get();
        final @Nullable World world = resolveWorldByIdOrName(network.worldId(), network.worldName());
        if (world == null) {
            messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        runOnRegion(world, 0, 0, () -> {
            final Optional<AetheryteNetwork> updatedOpt = registry.updateNetwork(
                    world, network.id(), existing -> existing.withOwner(identity.id(), identity.name()));
            if (updatedOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            sender.sendMessage(messages.commandAetheryteNetworkSetOwner(sender, updatedOpt.get(), identity.name()));
        });
    }

    /**
     * Changes a network's visibility via {@code /clickportals aetheryte network set <id> visibility} (#74).
     */
    public void adminSetNetworkVisibility(
            final CommandSender sender,
            final String rawNetworkId,
            final AetheryteVisibility visibility
    ) {
        final Optional<AetheryteNetwork> netOpt = resolveAdminNetworkById(rawNetworkId);
        if (netOpt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final AetheryteNetwork network = netOpt.get();
        final @Nullable World world = resolveWorldByIdOrName(network.worldId(), network.worldName());
        if (world == null) {
            messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        runOnRegion(world, 0, 0, () -> {
            final Optional<AetheryteNetwork> updatedOpt = registry.updateNetwork(
                    world, network.id(), existing -> existing.withVisibility(visibility));
            if (updatedOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            refreshNetworkMemberHolograms(world, network.id());
            sender.sendMessage(messages.commandAetheryteNetworkSetVisibility(sender, updatedOpt.get()));
        });
    }

    /**
     * Reassigns a network's Hub Aetheryte via {@code /clickportals aetheryte network set <id> hub} (#74).
     */
    public void adminSetNetworkHub(
            final CommandSender sender,
            final String rawNetworkId,
            final String rawHubId
    ) {
        final Optional<AetheryteNetwork> netOpt = resolveAdminNetworkById(rawNetworkId);
        if (netOpt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final Optional<Aetheryte> hubOpt = resolveAetheryteById(rawHubId);
        if (hubOpt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NOT_FOUND);
            return;
        }
        final AetheryteNetwork network = netOpt.get();
        final Aetheryte hub = hubOpt.get();
        if (!hub.worldId().equals(network.worldId())) {
            sender.sendMessage(messages.commandAetheryteNetworkWorldMismatch(sender, network.worldName()));
            return;
        }
        if (hub.networkId() != null || !variationRegistry.getOrDefault(hub.variation()).canBeNetworkHub()) {
            messages.send(sender, MessageKey.ERROR_HUB_NOT_ALLOWED);
            return;
        }
        final @Nullable World world = resolveWorldByIdOrName(network.worldId(), network.worldName());
        if (world == null) {
            messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        runOnRegion(world, hub.blockX(), hub.blockZ(), () -> {
            final Optional<Aetheryte> latestHubOpt = registry.getById(hub.id());
            if (latestHubOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NOT_FOUND);
                return;
            }
            final Aetheryte latestHub = latestHubOpt.get();
            if (latestHub.networkId() != null || !variationRegistry.getOrDefault(latestHub.variation()).canBeNetworkHub()) {
                messages.send(sender, MessageKey.ERROR_HUB_NOT_ALLOWED);
                return;
            }
            final Optional<AetheryteNetwork> updatedOpt = registry.updateNetwork(
                    world, network.id(), existing -> existing.withHubAetheryteId(latestHub.id()));
            if (updatedOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            refreshNetworkMemberHolograms(world, network.id());
            refreshHologramSafe(latestHub);
            sender.sendMessage(messages.commandAetheryteNetworkSetHub(sender, updatedOpt.get(), latestHub));
        });
    }

    /**
     * Adds or removes a player on a network's invite list via {@code /clickportals aetheryte network invite} (#74).
     */
    public void adminUpdateNetworkInvite(
            final CommandSender sender,
            final String rawNetworkId,
            final String rawPlayer,
            final boolean add
    ) {
        final Optional<AetheryteNetwork> netOpt = resolveAdminNetworkById(rawNetworkId);
        if (netOpt.isEmpty()) {
            messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        final Optional<ResolvedPlayer> identityOpt = resolvePlayerIdentity(rawPlayer);
        if (identityOpt.isEmpty()) {
            sender.sendMessage(messages.get(
                    sender,
                    MessageKey.ERROR_PLAYER_NOT_FOUND,
                    Placeholder.unparsed("player", rawPlayer.strip())
            ));
            return;
        }
        final ResolvedPlayer targetPlayer = identityOpt.get();
        final AetheryteNetwork network = netOpt.get();
        final @Nullable World world = resolveWorldByIdOrName(network.worldId(), network.worldName());
        if (world == null) {
            messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
            return;
        }
        runOnRegion(world, 0, 0, () -> {
            final Optional<AetheryteNetwork> latestOpt = registry.getNetworkById(network.id());
            if (latestOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            final AetheryteNetwork latest = latestOpt.get();
            if (add) {
                if (latest.ownerId().equals(targetPlayer.id())) {
                    messages.send(sender, MessageKey.ERROR_INVITE_SELF);
                    return;
                }
                if (latest.invitedPlayers().contains(targetPlayer.id())) {
                    sender.sendMessage(messages.get(
                            sender, MessageKey.ERROR_ALREADY_INVITED,
                            Placeholder.unparsed("player", targetPlayer.name())));
                    return;
                }
            } else if (!latest.invitedPlayers().contains(targetPlayer.id())) {
                messages.send(sender, MessageKey.ERROR_NOT_INVITED);
                return;
            }
            final Optional<AetheryteNetwork> updatedOpt = registry.updateNetwork(
                    world,
                    latest.id(),
                    existing -> add
                            ? existing.addInvitee(targetPlayer.id())
                            : existing.removeInvitee(targetPlayer.id())
            );
            if (updatedOpt.isEmpty()) {
                messages.send(sender, MessageKey.ERROR_NETWORK_NOT_FOUND);
                return;
            }
            sender.sendMessage(messages.commandAetheryteNetworkInviteUpdated(
                    sender, updatedOpt.get(), targetPlayer.name(), add));
        });
    }

    private void cleanupOrRefreshOldNetwork(final World world, final UUID oldNetId) {
        final boolean shouldDeleteLegacy = registry.countAetherytesInNetwork(oldNetId) == 0
                && registry.getNetworkById(oldNetId).map(n -> n.hubAetheryteId() == null).orElse(false);
        if (shouldDeleteLegacy) {
            registry.unregisterNetwork(world, oldNetId);
        } else {
            refreshNetworkMemberHolograms(world, oldNetId);
        }
    }

    public Optional<AetheryteNetwork> resolveAdminNetworkById(final @Nullable String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return Optional.empty();
        }
        final String trimmed = rawId.strip();
        final @Nullable UUID parsed = tryParseUuid(trimmed);
        if (parsed != null) {
            return registry.getNetworkById(parsed);
        }
        final String prefix = trimmed.toLowerCase(Locale.ROOT);
        AetheryteNetwork uniqueMatch = null;
        for (final AetheryteNetwork entry : registry.getAllNetworks()) {
            if (entry.id().toString().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                if (uniqueMatch != null) {
                    return Optional.empty();
                }
                uniqueMatch = entry;
            }
        }
        return Optional.ofNullable(uniqueMatch);
    }

    private String resolveNetworkOwnerName(
            final AetheryteNetwork network,
            final CommandSender viewer,
            final @Nullable Map<UUID, String> cache
    ) {
        if (network.ownerName() != null && !network.ownerName().isBlank()) {
            return network.ownerName();
        }
        return resolvePlayerNameByUuid(network.ownerId(), viewer, cache);
    }

    private String resolvePlayerNameByUuid(
            final UUID uuid,
            final CommandSender viewer,
            final @Nullable Map<UUID, String> cache
    ) {
        if (cache != null) {
            final String cached = cache.get(uuid);
            if (cached != null) {
                return cached;
            }
        }
        String name = null;
        try {
            if (Bukkit.getServer() != null) {
                final Player online = Bukkit.getPlayer(uuid);
                if (online != null) {
                    name = online.getName();
                }
            }
        } catch (final Throwable ignored) {
            // Ignore in unit tests without Bukkit server
        }
        if (name == null || name.isBlank()) {
            name = ownerNameLookup.apply(uuid);
        }
        final String resolved = (name != null && !name.isBlank())
                ? name
                : PlainTextComponentSerializer.plainText().serialize(messages.get(viewer, MessageKey.DIALOG_WARP_UNKNOWN_OWNER));
        if (cache != null) {
            cache.put(uuid, resolved);
        }
        return resolved;
    }

    private String resolveNetworkHubShortDisplay(final AetheryteNetwork network) {
        if (network.hubAetheryteId() == null) {
            return "none";
        }
        return registry.getById(network.hubAetheryteId())
                .map(Aetheryte::name)
                .orElse(network.hubAetheryteId().toString().substring(0, 8));
    }

    private String resolveNetworkHubFullDisplay(final AetheryteNetwork network) {
        if (network.hubAetheryteId() == null) {
            return "none";
        }
        return registry.getById(network.hubAetheryteId())
                .map(hub -> hub.name() + " (" + hub.id() + ")")
                .orElse(network.hubAetheryteId().toString());
    }

    private @Nullable ResolvedPlayer resolveAdminOwner(final CommandSender sender, final @Nullable String rawOwner) {
        if (rawOwner != null && !rawOwner.isBlank()) {
            return resolvePlayerIdentity(rawOwner).orElse(null);
        }
        if (sender instanceof Player player) {
            return new ResolvedPlayer(player.getUniqueId(), player.getName());
        }
        return new ResolvedPlayer(new UUID(0L, 0L), "Server");
    }

    private @Nullable UUID resolveAdminNetworkUuidInput(final World world, final String trimmed) {
        final @Nullable UUID parsed = tryParseUuid(trimmed);
        if (parsed != null) {
            return parsed;
        }
        final String prefix = trimmed.toLowerCase(Locale.ROOT);
        UUID uniqueMatch = null;
        for (final AetheryteNetwork net : registry.getNetworksByWorld(world.getUID())) {
            if (net.id().toString().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                if (uniqueMatch != null) {
                    return null;
                }
                uniqueMatch = net.id();
            }
        }
        return uniqueMatch;
    }

    private static @Nullable UUID tryParseUuid(final String raw) {
        try {
            return UUID.fromString(raw);
        } catch (final IllegalArgumentException ignored) {
            return null;
        }
    }

    private static @Nullable String normalizeFilter(final @Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        final String trimmed = raw.strip();
        return "*".equals(trimmed) ? null : trimmed;
    }

    private static @Nullable World resolveWorldByIdOrName(final UUID worldId, final String worldName) {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            final World byId = Bukkit.getWorld(worldId);
            return byId != null ? byId : Bukkit.getWorld(worldName);
        } catch (final Throwable ignored) {
            return null;
        }
    }

    private void runOnRegion(final World world, final int blockX, final int blockZ, final Runnable task) {
        try {
            if (Bukkit.getServer() != null && Bukkit.getRegionScheduler() != null) {
                Bukkit.getRegionScheduler().execute(plugin, world, blockX >> 4, blockZ >> 4, task);
                return;
            }
        } catch (final Throwable ignored) {
            // Fall back to direct execution in standalone tests without a Bukkit server
        }
        task.run();
    }

    private void refreshHologramSafe(final Aetheryte aetheryte) {
        try {
            hologramService.hideAetheryte(aetheryte.id());
            hologramService.showAetheryte(aetheryte);
        } catch (final Exception e) {
            plugin.getSLF4JLogger().warn("Failed to refresh hologram for Aetheryte {}", aetheryte.id(), e);
        }
    }

    private void refreshAllVisualsSafe(final World world, final Aetheryte aetheryte, final AetheryteVariation variation) {
        modelService.unregisterAetheryte(aetheryte.id());
        modelService.registerAetheryte(aetheryte, variation, world);
        refreshHologramSafe(aetheryte);
    }

    /**
     * Collects Aetherytes within the player's chunk view distance for visual refresh (#20 Option A),
     * falling back to all Aetherytes in {@code worldId} when player location is unavailable (e.g. unit test mocks).
     */
    public static List<Aetheryte> collectVisibleAetherytes(
            final AetheryteRegistry registry,
            final Player player,
            final UUID worldId
    ) {
        final Location loc = player.getLocation();
        if (loc == null) {
            return registry.getByWorld(worldId);
        }
        final int viewDistance = resolveEffectiveViewDistance(player);
        final int centerChunkX = loc.getBlockX() >> 4;
        final int centerChunkZ = loc.getBlockZ() >> 4;
        final List<Aetheryte> visible = new ArrayList<>();
        for (int cx = centerChunkX - viewDistance; cx <= centerChunkX + viewDistance; cx++) {
            for (int cz = centerChunkZ - viewDistance; cz <= centerChunkZ + viewDistance; cz++) {
                final List<Aetheryte> chunkList = registry.getByChunk(worldId, cx, cz);
                if (!chunkList.isEmpty()) {
                    visible.addAll(chunkList);
                }
            }
        }
        return visible;
    }

    private static int resolveEffectiveViewDistance(final Player player) {
        final int playerDist = player.getSendViewDistance();
        if (playerDist > 0) {
            return Math.min(playerDist, 64);
        }
        final org.bukkit.Server server = Bukkit.getServer();
        if (server != null && server.getViewDistance() > 0) {
            return Math.min(server.getViewDistance(), 64);
        }
        return 10;
    }
}
