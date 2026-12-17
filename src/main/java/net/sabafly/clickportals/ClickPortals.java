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
package net.sabafly.clickportals;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import kr.toxicity.model.api.BetterModel;
import net.sabafly.clickportals.aetheryte.Aetheryte;
import net.sabafly.clickportals.aetheryte.AetheryteRegistry;
import net.sabafly.clickportals.command.ClickPortalsCommand;
import net.sabafly.clickportals.config.ConfigManager;
import net.sabafly.clickportals.config.PluginConfig;
import net.sabafly.clickportals.dialog.AetheryteDialogFactory;
import net.sabafly.clickportals.economy.EconomyProvider;
import net.sabafly.clickportals.economy.NoopEconomyProvider;
import net.sabafly.clickportals.economy.VaultEconomyProvider;
import net.sabafly.clickportals.item.AetheryteItemFactory;
import net.sabafly.clickportals.listener.AetheryteListener;
import net.sabafly.clickportals.listener.UpdateNotifyListener;
import net.sabafly.clickportals.message.MessageKey;
import net.sabafly.clickportals.message.Messages;
import net.sabafly.clickportals.model.AetheryteModelService;
import net.sabafly.clickportals.model.BetterModelAetheryteModelService;
import net.sabafly.clickportals.route.DimensionRouter;
import net.sabafly.clickportals.service.AetheryteService;
import net.sabafly.clickportals.service.ConfiguredWarpCostEvaluator;
import net.sabafly.clickportals.sound.SoundService;
import net.sabafly.clickportals.update.UpdateChecker;
import net.sabafly.clickportals.variation.AetheryteVariation;
import net.sabafly.clickportals.variation.VariationRegistry;
import net.sabafly.clickportals.visual.CastImmobilizeService;
import net.sabafly.clickportals.visual.HologramService;
import net.sabafly.clickportals.visual.NoopHologramService;
import net.sabafly.clickportals.visual.PacketEventsCastImmobilizeService;
import net.sabafly.clickportals.visual.PacketEventsHologramService;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.jspecify.annotations.Nullable;

/**
 * ClickPortals main plugin class for Paper and Folia.
 */
@SuppressWarnings("UnstableApiUsage")
public final class ClickPortals extends JavaPlugin {

    private @Nullable ConfigManager configManager;
    private @Nullable VariationRegistry variationRegistry;
    private @Nullable Messages messages;
    private @Nullable AetheryteRegistry registry;
    private @Nullable HologramService hologramService;
    private @Nullable CastImmobilizeService castImmobilizeService;
    private @Nullable AetheryteModelService modelService;
    private @Nullable AetheryteService aetheryteService;
    private @Nullable AetheryteDialogFactory dialogFactory;
    private @Nullable AetheryteListener aetheryteListener;
    private @Nullable SoundService soundService;
    private @Nullable UpdateChecker updateChecker;
    private volatile EconomyProvider economyProvider = NoopEconomyProvider.INSTANCE;
    private volatile DimensionRouter dimensionRouter = new DimensionRouter(net.sabafly.clickportals.route.DimensionRoutesConfig.defaults());

    @Override
    public void onEnable() {
        final ConfigManager cfgManager = new ConfigManager(getDataPath().resolve("config.yml"), getSLF4JLogger());
        this.configManager = cfgManager;
        final PluginConfig config = cfgManager.load();

        final Messages msgService = Messages.load(
                getDataPath().resolve("lang"),
                config.defaultLocale(),
                config.useClientLocale(),
                getSLF4JLogger()
        );
        this.messages = msgService;

        final VariationRegistry variations = VariationRegistry.load(
                getDataPath().resolve("aetheryte"),
                getSLF4JLogger(),
                !cfgManager.pendingLegacyMigration() && cfgManager.lastLoadSuccessful()
        );
        this.variationRegistry = variations;

        final AetheryteRegistry aetheryteRegistry = new AetheryteRegistry(
                task -> {
                    if (!isEnabled()) {
                        task.run();
                        return;
                    }
                    try {
                        Bukkit.getGlobalRegionScheduler().execute(this, task);
                    } catch (final Throwable t) {
                        task.run();
                    }
                },
                Bukkit::getWorld
        );
        this.registry = aetheryteRegistry;

        final AetheryteModelService modelSvc = createModelService();
        this.modelService = modelSvc;

        for (final World world : Bukkit.getWorlds()) {
            final List<Aetheryte> loaded = aetheryteRegistry.loadWorld(world);
            for (final Aetheryte aetheryte : loaded) {
                final AetheryteVariation var = variations.getOrDefault(aetheryte.variation());
                modelSvc.registerAetheryte(aetheryte, var, world);
            }
        }

        final HologramService activeHologramService = createHologramService(
                config,
                variations,
                msgService,
                this::hasExternalModel
        );
        this.hologramService = activeHologramService;

        this.economyProvider = resolveEconomyProvider();
        this.dimensionRouter = new DimensionRouter(config.dimensions());

        final ConfiguredWarpCostEvaluator warpEvaluator = new ConfiguredWarpCostEvaluator(
                () -> cfgManager.config(),
                variations,
                () -> this.economyProvider,
                () -> this.dimensionRouter,
                msgService,
                Bukkit::getWorld,
                aetheryteRegistry
        );

        final AetheryteService service = new AetheryteService(
                this,
                aetheryteRegistry,
                variations,
                activeHologramService,
                modelSvc,
                msgService,
                () -> cfgManager.config().maxAetherytesPerPlayer(),
                () -> cfgManager.config().placementCooldownTicks(),
                () -> cfgManager.config().minDistanceBetweenAetherytes(),
                AetheryteService::resolveCurrentTick,
                PacketEventsHologramService::sendPlacementCooldown,
                (player, source, destination) -> AetheryteService.WarpEvaluation.permitted(msgService.freeCostLabel(player))
        );
        final CastImmobilizeService immobilizeService = new PacketEventsCastImmobilizeService();
        this.castImmobilizeService = immobilizeService;

        service.setCostEvaluator(warpEvaluator);
        service.setEconomyProvider(this.economyProvider);
        service.setMaxFavoritesPerPlayerSupplier(() -> cfgManager.config().maxFavoritesPerPlayer());
        service.setMaxNetworksPerPlayerSupplier(() -> cfgManager.config().limits().maxNetworksPerPlayer());
        service.setGlobalCastSupplier(() -> cfgManager.config().warp().cast());
        service.setGlobalHubToNetworkCastSupplier(() -> cfgManager.config().warp().hubToNetworkCast());
        service.setGlobalPetsWarpSupplier(() -> cfgManager.config().warp().pets());
        service.setDimensionConfigSupplier(() -> cfgManager.config().dimensions());
        service.setDelayedVisualRefreshSupplier(() -> cfgManager.config().hologramDelayedRefreshFallback());
        service.setCastImmobilizeService(immobilizeService);
        final SoundService activeSoundService = new SoundService(
                this,
                () -> cfgManager.config().sounds(),
                variations,
                aetheryteRegistry
        );
        this.soundService = activeSoundService;
        service.setSoundService(activeSoundService);
        activeSoundService.startAmbientTask();
        this.aetheryteService = service;
        final AetheryteDialogFactory dialogs = new AetheryteDialogFactory(service, msgService);
        this.dialogFactory = dialogs;

        bindInteractionHandler(activeHologramService, aetheryteRegistry, dialogs);

        AetheryteItemFactory.registerRecipes(variations, msgService);

        final AetheryteListener listener = new AetheryteListener(
                this,
                aetheryteRegistry,
                service,
                dialogs,
                activeHologramService,
                msgService
        );
        this.aetheryteListener = listener;
        Bukkit.getPluginManager().registerEvents(listener, this);

        final UpdateChecker checker = new UpdateChecker(
                this,
                () -> cfgManager.config().updateChecker(),
                msgService
        );
        this.updateChecker = checker;
        Bukkit.getPluginManager().registerEvents(new UpdateNotifyListener(this, checker), this);
        checker.start();

        BetterModel.platform().addReloadEndHandler(result -> {
            if (isEnabled()) {
                try {
                    Bukkit.getGlobalRegionScheduler().execute(this, this::syncAllAetheryteModels);
                } catch (final Throwable t) {
                    syncAllAetheryteModels();
                }
            }
        });

        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            event.registrar().register(
                    ClickPortalsCommand.createCommand(this, variations, msgService, service),
                    "ClickPortals management command",
                    List.of("cp")
            );
        });

        for (final Player player : Bukkit.getOnlinePlayers()) {
            final Collection<Aetheryte> visibleAetherytes =
                    AetheryteService.collectVisibleAetherytes(aetheryteRegistry, player, player.getWorld().getUID());
            activeHologramService.refreshPlayer(player, visibleAetherytes);
            modelSvc.refreshPlayer(player, visibleAetherytes);
        }

        getComponentLogger().info(
                "ClickPortals enabled ({} aetherytes, {} variations loaded).",
                aetheryteRegistry.getAll().size(),
                variations.ids().size()
        );
    }

    @Override
    public void onDisable() {
        AetheryteItemFactory.unregisterRecipes();
        if (updateChecker != null) {
            updateChecker.stop();
            updateChecker = null;
        }
        if (soundService != null) {
            soundService.stopAmbientTask();
            soundService = null;
        }
        if (modelService != null) {
            modelService.destroyAll();
            modelService = null;
        }
        if (hologramService != null) {
            hologramService.destroyAll();
            hologramService = null;
        }
        if (registry != null) {
            registry.flushDirtyWorlds();
            registry.clear();
            registry = null;
        }
        aetheryteListener = null;
        dialogFactory = null;
        if (aetheryteService != null) {
            aetheryteService.cancelAllCasts();
            if (!aetheryteService.flushPendingRefunds()) {
                getSLF4JLogger().error(
                        "CRITICAL: Failed to flush pending refunds to disk during shutdown ({} player(s), {} item(s) unpersisted).",
                        aetheryteService.pendingRefundPlayerCount(),
                        aetheryteService.pendingRefundItemCount()
                );
            }
            aetheryteService = null;
        }
        if (castImmobilizeService != null) {
            castImmobilizeService.destroy();
            castImmobilizeService = null;
        }
        variationRegistry = null;
        messages = null;
        configManager = null;
        getComponentLogger().info("ClickPortals disabled.");
    }

    /**
     * Reloads configuration, language files, variation files, crafting recipes, and client-side holograms
     * on the global region scheduler (#19, #37, #38).
     */
    public void reloadPlugin(final CommandSender sender) {
        final ConfigManager cfgManager = this.configManager;
        final VariationRegistry variations = this.variationRegistry;
        final Messages msgService = this.messages;
        final AetheryteRegistry aetheryteRegistry = this.registry;
        final HologramService currentHologramService = this.hologramService;
        final AetheryteService service = this.aetheryteService;
        final AetheryteDialogFactory dialogs = this.dialogFactory;
        final AetheryteListener listener = this.aetheryteListener;
        if (cfgManager == null
                || variations == null
                || msgService == null
                || aetheryteRegistry == null
                || currentHologramService == null
                || service == null
                || dialogs == null
                || listener == null) {
            return;
        }

        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            service.cancelAllCasts();
            final PluginConfig reloadedConfig = cfgManager.reload();
            if (!cfgManager.lastLoadSuccessful()) {
                msgService.send(sender, MessageKey.COMMAND_RELOAD_FAILED);
                return;
            }
            msgService.reload(
                    getDataPath().resolve("lang"),
                    reloadedConfig.defaultLocale(),
                    reloadedConfig.useClientLocale(),
                    getSLF4JLogger()
            );
            variations.reload(getDataPath().resolve("aetheryte"), getSLF4JLogger());
            try {
                AetheryteItemFactory.registerRecipes(variations, msgService);
            } catch (final Throwable t) {
                getSLF4JLogger().warn("Failed to refresh crafting recipes on reload: {}", t.getMessage());
            }

            if (this.modelService != null) {
                this.modelService.destroyAll();
            }
            final AetheryteModelService reloadedModelService = createModelService();
            this.modelService = reloadedModelService;
            service.setModelService(reloadedModelService);

            final HologramService activeHologramService = resolveReloadedHologramService(
                    reloadedConfig,
                    variations,
                    msgService,
                    aetheryteRegistry,
                    dialogs
            );
            this.hologramService = activeHologramService;
            service.setHologramService(activeHologramService);
            listener.setHologramService(activeHologramService);

            this.economyProvider = resolveEconomyProvider();
            this.dimensionRouter = new DimensionRouter(reloadedConfig.dimensions());
            service.setEconomyProvider(this.economyProvider);
            service.setGlobalCastSupplier(() -> cfgManager.config().warp().cast());
            service.setGlobalHubToNetworkCastSupplier(() -> cfgManager.config().warp().hubToNetworkCast());
            service.setGlobalPetsWarpSupplier(() -> cfgManager.config().warp().pets());
            service.setMaxNetworksPerPlayerSupplier(() -> cfgManager.config().limits().maxNetworksPerPlayer());
            service.setCostEvaluator(new ConfiguredWarpCostEvaluator(
                    () -> cfgManager.config(),
                    variations,
                    () -> this.economyProvider,
                    () -> this.dimensionRouter,
                    msgService,
                    Bukkit::getWorld,
                    aetheryteRegistry
            ));

            syncAllAetheryteModels();
            if (this.soundService != null) {
                this.soundService.reload();
                this.soundService.startAmbientTask();
            }
            if (this.updateChecker != null) {
                this.updateChecker.reload();
            }
            msgService.send(sender, MessageKey.COMMAND_RELOADED);
            getComponentLogger().info(
                    "ClickPortals configuration, translations, and {} variations reloaded.",
                    variations.ids().size()
            );
        });
    }

    /**
     * Synchronizes all registered Aetherytes with their 3D models and refreshes player visuals (#46).
     */
    public void syncAllAetheryteModels() {
        if (!isEnabled()) {
            return;
        }
        final AetheryteModelService currentModelService = this.modelService;
        final AetheryteRegistry currentRegistry = this.registry;
        final VariationRegistry currentVariations = this.variationRegistry;
        final HologramService currentHologramService = this.hologramService;

        if (currentModelService == null || currentRegistry == null || currentVariations == null) {
            return;
        }

        for (final World world : Bukkit.getWorlds()) {
            final Collection<Aetheryte> aetherytes = currentRegistry.getByWorld(world.getUID());
            for (final Aetheryte aetheryte : aetherytes) {
                final AetheryteVariation var = currentVariations.getOrDefault(aetheryte.variation());
                if (var.bettermodel().enabled()) {
                    currentModelService.registerAetheryte(aetheryte, var, world);
                }
            }
        }

        if (currentHologramService != null) {
            for (final Player player : Bukkit.getOnlinePlayers()) {
                player.getScheduler().run(this, task -> {
                    if (player.isOnline()) {
                        final Collection<Aetheryte> visibleAetherytes =
                                AetheryteService.collectVisibleAetherytes(currentRegistry, player, player.getWorld().getUID());
                        currentHologramService.refreshPlayer(player, visibleAetherytes);
                        currentModelService.refreshPlayer(player, visibleAetherytes);
                    }
                }, null);
            }
        }
    }

    /**
     * Re-evaluates {@code hologram.enabled} on reload, switching between {@link PacketEventsHologramService}
     * and {@link NoopHologramService} and destroying existing displays when disabled.
     */
    private HologramService resolveReloadedHologramService(
            final PluginConfig reloadedConfig,
            final VariationRegistry variations,
            final Messages msgService,
            final AetheryteRegistry aetheryteRegistry,
            final AetheryteDialogFactory dialogs
    ) {
        final HologramService current = this.hologramService != null
                ? this.hologramService
                : NoopHologramService.INSTANCE;
        if (!reloadedConfig.hologramEnabled()) {
            if (current != NoopHologramService.INSTANCE) {
                current.destroyAll();
            }
            this.hologramService = NoopHologramService.INSTANCE;
            return NoopHologramService.INSTANCE;
        }
        if (current == NoopHologramService.INSTANCE) {
            final HologramService created = createHologramService(
                    reloadedConfig,
                    variations,
                    msgService,
                    this::hasExternalModel
            );
            bindInteractionHandler(created, aetheryteRegistry, dialogs);
            this.hologramService = created;
            return created;
        }
        current.updateSettings(reloadedConfig);
        return current;
    }

    /**
     * Registers the virtual interaction entity callback on the given {@link HologramService}.
     */
    private void bindInteractionHandler(
            final HologramService targetService,
            final AetheryteRegistry aetheryteRegistry,
            final AetheryteDialogFactory dialogs
    ) {
        targetService.setInteractionHandler((player, aetheryteId) ->
                player.getScheduler().run(this, task -> {
                    final AetheryteService service = this.aetheryteService;
                    if (service == null) {
                        return;
                    }
                    aetheryteRegistry.getById(aetheryteId)
                            .filter(aetheryte -> service.isWithinReach(player, aetheryte))
                            .ifPresent(aetheryte -> AetheryteListener.handleAetheryteInteract(
                                    service,
                                    this.modelService,
                                    dialogs,
                                    player,
                                    aetheryte
                            ));
                }, null)
        );
    }

    /**
     * Returns the active {@link ConfigManager}, if the plugin is enabled.
     */
    public @Nullable ConfigManager configManager() {
        return configManager;
    }

    /**
     * Returns the active {@link VariationRegistry}, if the plugin is enabled.
     */
    public @Nullable VariationRegistry variationRegistry() {
        return variationRegistry;
    }

    /**
     * Returns the active {@link Messages} service, if the plugin is enabled.
     */
    public @Nullable Messages messages() {
        return messages;
    }

    /**
     * Returns the active {@link AetheryteModelService}, if the plugin is enabled (#46).
     */
    public @Nullable AetheryteModelService modelService() {
        return modelService;
    }

    /**
     * Creates the {@link HologramService} using PacketEvents (unless holograms are disabled in config).
     */
    private HologramService createHologramService(
            final PluginConfig config,
            final VariationRegistry variations,
            final Messages msgService,
            final java.util.function.Predicate<java.util.UUID> externalModelPredicate
    ) {
        if (!config.hologramEnabled()) {
            return NoopHologramService.INSTANCE;
        }
        return new PacketEventsHologramService(
                this,
                config.hologramViewDistance(),
                variations,
                msgService,
                externalModelPredicate
        );
    }

    /**
     * Resolves the active {@link EconomyProvider}, hooking into Vault if present (#16).
     */
    private EconomyProvider resolveEconomyProvider() {
        if (Bukkit.getPluginManager().isPluginEnabled("Vault")) {
            final RegisteredServiceProvider<net.milkbowl.vault.economy.Economy> rsp =
                    Bukkit.getServicesManager().getRegistration(net.milkbowl.vault.economy.Economy.class);
            if (rsp != null && rsp.getProvider() != null) {
                getSLF4JLogger().info("Hooked into Vault economy: {}", rsp.getProvider().getName());
                return new VaultEconomyProvider(rsp.getProvider());
            }
        }
        getSLF4JLogger().info("Vault economy provider not available; currency costs disabled.");
        return NoopEconomyProvider.INSTANCE;
    }

    /**
     * Creates the {@link BetterModelAetheryteModelService} (#46, #65).
     */
    private AetheryteModelService createModelService() {
        return new BetterModelAetheryteModelService(getSLF4JLogger());
    }

    /**
     * Checks whether an external 3D model (e.g. BetterModel) is currently active for the given Aetheryte (#46).
     *
     * @param aetheryteId the Aetheryte UUID to check
     * @return {@code true} if an external model is currently active, {@code false} otherwise
     */
    private boolean hasExternalModel(final UUID aetheryteId) {
        final AetheryteModelService current = this.modelService;
        return current != null && current.hasModel(aetheryteId);
    }
}
