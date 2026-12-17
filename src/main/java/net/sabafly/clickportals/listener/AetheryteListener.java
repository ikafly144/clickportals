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
package net.sabafly.clickportals.listener;

import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.sabafly.clickportals.ClickPortals;
import net.sabafly.clickportals.aetheryte.Aetheryte;
import net.sabafly.clickportals.aetheryte.AetheryteRegistry;
import net.sabafly.clickportals.dialog.AetheryteDialogFactory;
import net.sabafly.clickportals.item.AetheryteItemFactory;
import net.sabafly.clickportals.message.MessageKey;
import net.sabafly.clickportals.message.Messages;
import net.sabafly.clickportals.model.AetheryteModelService;
import net.sabafly.clickportals.model.ModelAnimationTrigger;
import net.sabafly.clickportals.service.AetheryteService;
import net.sabafly.clickportals.service.ClearanceChecker;
import net.sabafly.clickportals.sound.SoundEventType;
import net.sabafly.clickportals.sound.SoundService;
import net.sabafly.clickportals.variation.AetheryteVariation;
import net.sabafly.clickportals.visual.HologramService;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLocaleChangeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;

/**
 * Bukkit event listener handling Aetheryte placement, interaction, protection, and world lifecycle
 * (#6, #12, #19, #37, #38, #42, #43).
 */
public final class AetheryteListener implements Listener {

    private final Plugin plugin;
    private final AetheryteRegistry registry;
    private final AetheryteService service;
    private final AetheryteDialogFactory dialogFactory;
    private volatile HologramService hologramService;
    private final Messages messages;

    /**
     * Creates a new {@link AetheryteListener} with default messages.
     */
    public AetheryteListener(
            final Plugin plugin,
            final AetheryteRegistry registry,
            final AetheryteDialogFactory dialogFactory,
            final HologramService hologramService
    ) {
        this(
                plugin,
                registry,
                new AetheryteService(plugin, registry, hologramService),
                dialogFactory,
                hologramService,
                Messages.defaults()
        );
    }

    /**
     * Creates a new {@link AetheryteListener} with explicit {@link Messages}.
     */
    public AetheryteListener(
            final Plugin plugin,
            final AetheryteRegistry registry,
            final AetheryteDialogFactory dialogFactory,
            final HologramService hologramService,
            final Messages messages
    ) {
        this(
                plugin,
                registry,
                new AetheryteService(plugin, registry, hologramService),
                dialogFactory,
                hologramService,
                messages
        );
    }

    /**
     * Creates a new {@link AetheryteListener} with full service dependencies.
     */
    public AetheryteListener(
            final Plugin plugin,
            final AetheryteRegistry registry,
            final AetheryteService service,
            final AetheryteDialogFactory dialogFactory,
            final HologramService hologramService,
            final Messages messages
    ) {
        this.plugin = plugin;
        this.registry = registry;
        this.service = service;
        this.dialogFactory = dialogFactory;
        this.hologramService = hologramService;
        this.messages = messages;
    }

    /**
     * Updates the active {@link HologramService} reference when {@code hologram.enabled} changes on reload.
     */
    public void setHologramService(final HologramService hologramService) {
        this.hologramService = hologramService;
    }

    /**
     * Re-syncs external models when the server finishes loading all plugins and worlds (#46).
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onServerLoad(final ServerLoadEvent event) {
        if (plugin instanceof ClickPortals clickPortals) {
            try {
                Bukkit.getGlobalRegionScheduler().runDelayed(plugin, task -> {
                    if (clickPortals.isEnabled()) {
                        clickPortals.syncAllAetheryteModels();
                    }
                }, 1L);
            } catch (final Throwable t) {
                if (clickPortals.isEnabled()) {
                    clickPortals.syncAllAetheryteModels();
                }
            }
        }
    }

    /**
     * Loads Aetherytes from the world's PDC and registers external models when a world is loaded (#46).
     */
    @EventHandler(priority = EventPriority.NORMAL)
    public void onWorldLoad(final WorldLoadEvent event) {
        final List<Aetheryte> loaded = registry.loadWorld(event.getWorld());
        for (final Aetheryte aetheryte : loaded) {
            final AetheryteVariation var = service.variationRegistry().getOrDefault(aetheryte.variation());
            service.modelService().registerAetheryte(aetheryte, var, event.getWorld());
        }
    }

    /**
     * Unloads Aetherytes and cleans up model trackers when a world is unloaded (#46).
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(final WorldUnloadEvent event) {
        final World world = event.getWorld();
        for (final Aetheryte aetheryte : registry.getByWorld(world.getUID())) {
            service.modelService().unregisterAetheryte(aetheryte.id());
        }
        hologramService.unloadWorld(world.getUID());
        registry.flushWorld(world);
        registry.unloadWorld(world.getUID());
    }

    /**
     * Handles right-click interactions on placed Aetherytes and with Aetheryte creation items (#37, #38, #42, #43).
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerInteract(final PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        final Block clicked = event.getClickedBlock();
        if (clicked == null) {
            return;
        }

        final Player player = event.getPlayer();
        final World world = clicked.getWorld();

        // 1. Check if clicking an existing Aetheryte directly or on the support face immediately below/adjacent
        final Optional<Aetheryte> existingDirect = registry.getByPosition(world, clicked.getX(), clicked.getY(), clicked.getZ());
        if (existingDirect.isPresent()) {
            event.setCancelled(true);
            if (event.getHand() == EquipmentSlot.HAND) {
                handleAetheryteInteract(service, service.modelService(), dialogFactory, player, existingDirect.get());
            }
            return;
        }

        final Block relativeBlock = clicked.getRelative(event.getBlockFace());
        final Optional<Aetheryte> existingRelative = registry.getByPosition(
                world,
                relativeBlock.getX(),
                relativeBlock.getY(),
                relativeBlock.getZ()
        );
        final Optional<String> itemVariationOpt = AetheryteItemFactory.variationIdOf(event.getItem());
        if (existingRelative.isPresent()
                && !isInteractableBlock(clicked)
                && itemVariationOpt.isEmpty()) {
            event.setCancelled(true);
            if (event.getHand() == EquipmentSlot.HAND) {
                handleAetheryteInteract(service, service.modelService(), dialogFactory, player, existingRelative.get());
            }
            return;
        }

        // 2. Check if using an Aetheryte creation item
        if (itemVariationOpt.isEmpty()) {
            return;
        }
        final String variationId = itemVariationOpt.get();

        event.setCancelled(true);
        if (!AetheryteService.canPlace(player)) {
            messages.send(player, MessageKey.ERROR_NO_PERMISSION);
            playErrorSound(service, player, variationId);
            return;
        }
        final var dimensionPlaceError = service.checkPlacementDimension(player, clicked.getWorld());
        if (dimensionPlaceError.isPresent()) {
            player.sendMessage(dimensionPlaceError.get());
            playErrorSound(service, player, variationId);
            return;
        }

        final Block targetBlock = AetheryteService.isReplaceableBlock(clicked)
                ? clicked
                : relativeBlock;

        if (registry.getByPosition(world, targetBlock.getX(), targetBlock.getY(), targetBlock.getZ()).isPresent()) {
            messages.send(player, MessageKey.ERROR_ALREADY_EXISTS);
            playErrorSound(service, player, variationId);
            return;
        }

        final Optional<Component> limitError = service.checkPlacementLimit(player, variationId);
        if (limitError.isPresent()) {
            player.sendMessage(limitError.get());
            playErrorSound(service, player, variationId);
            return;
        }

        final Optional<Component> cooldownError = service.checkPlacementCooldown(player, variationId);
        if (cooldownError.isPresent()) {
            player.sendMessage(cooldownError.get());
            playErrorSound(service, player, variationId);
            return;
        }

        final Optional<Component> distanceError = service.checkPlacementDistance(
                player,
                world,
                targetBlock.getX(),
                targetBlock.getY(),
                targetBlock.getZ(),
                variationId
        );
        if (distanceError.isPresent()) {
            player.sendMessage(distanceError.get());
            playErrorSound(service, player, variationId);
            return;
        }

        final AetheryteVariation variation = service.variationRegistry().getOrDefault(variationId);
        if (!ClearanceChecker.hasClearance(
                world,
                targetBlock.getX(),
                targetBlock.getY(),
                targetBlock.getZ(),
                variation
        )) {
            service.sendClearanceError(player, variation);
            playErrorSound(service, player, variationId);
            return;
        }

        handleInteractDuringCast(player);
        dialogFactory.openCreateDialog(
                player,
                world,
                targetBlock.getX(),
                targetBlock.getY(),
                targetBlock.getZ(),
                variationId
        );
    }

    /**
     * Handles right-clicking a placed or virtual Aetheryte: cancels an in-progress warp cast if present,
     * otherwise triggers the interact animation and opens the warp dialog.
     */
    public static void handleAetheryteInteract(
            final AetheryteService service,
            final @Nullable AetheryteModelService modelService,
            final AetheryteDialogFactory dialogFactory,
            final Player player,
            final Aetheryte aetheryte
    ) {
        if (service.cancelCast(player, AetheryteService.CastCancelReason.INTERACT)) {
            return;
        }
        if (modelService != null) {
            modelService.triggerAnimation(aetheryte.id(), ModelAnimationTrigger.ON_INTERACT);
        }
        final SoundService sounds = service.soundService();
        if (sounds != null) {
            sounds.playToPlayer(player, SoundEventType.INTERACT, aetheryte.variation());
        }
        dialogFactory.openWarpDialog(player, aetheryte);
    }

    private static void playErrorSound(
            final AetheryteService service,
            final Player player,
            final String variationId
    ) {
        final SoundService sounds = service.soundService();
        if (sounds != null) {
            sounds.playError(player, variationId);
        }
    }

    /**
     * Prevents direct block placement of the Aetheryte creation item or placing blocks into an occupied Aetheryte space.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockPlace(final BlockPlaceEvent event) {
        if (AetheryteItemFactory.isAetheryteItem(event.getItemInHand())) {
            event.setCancelled(true);
            return;
        }
        final Block placed = event.getBlockPlaced();
        if (registry.getByPosition(placed.getWorld(), placed.getX(), placed.getY(), placed.getZ()).isPresent()) {
            event.setCancelled(true);
            messages.send(event.getPlayer(), MessageKey.ERROR_ALREADY_EXISTS);
        }
    }

    /**
     * Protects placed Aetheryte positions from direct breaking.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(final BlockBreakEvent event) {
        final Block block = event.getBlock();
        final Optional<Aetheryte> protectedTarget = registry.getByPosition(block.getWorld(), block.getX(), block.getY(), block.getZ());
        if (protectedTarget.isPresent()) {
            event.setCancelled(true);
            messages.send(event.getPlayer(), MessageKey.ERROR_PROTECTED_BREAK);
            playErrorSound(service, event.getPlayer(), protectedTarget.get().variation());
        }
    }

    /**
     * Protects placed Aetherytes from block explosions.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(final BlockExplodeEvent event) {
        protectExplosionBlocks(event.blockList());
    }

    /**
     * Protects placed Aetherytes from entity explosions.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(final EntityExplodeEvent event) {
        protectExplosionBlocks(event.blockList());
    }

    /**
     * Prevents pistons from pushing placed Aetherytes.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonExtend(final BlockPistonExtendEvent event) {
        if (containsAetheryte(event.getBlocks())) {
            event.setCancelled(true);
        }
    }

    /**
     * Prevents sticky pistons from pulling placed Aetherytes.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonRetract(final BlockPistonRetractEvent event) {
        if (containsAetheryte(event.getBlocks())) {
            event.setCancelled(true);
        }
    }

    /**
     * Refreshes client-side holograms when a player joins the server.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(final PlayerJoinEvent event) {
        scheduleHologramRefresh(event.getPlayer());
        service.processPendingRefunds(event.getPlayer());
    }

    /**
     * Refreshes client-side holograms when a player changes worlds.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(final PlayerChangedWorldEvent event) {
        scheduleHologramRefresh(event.getPlayer());
    }

    /**
     * Refreshes client-side holograms when a player respawns.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerRespawn(final PlayerRespawnEvent event) {
        scheduleHologramRefresh(event.getPlayer());
    }

    /**
     * Refreshes client-side holograms when a player changes their client language setting (#19).
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerLocaleChange(final PlayerLocaleChangeEvent event) {
        scheduleHologramRefresh(event.getPlayer());
    }

    /**
     * Cleans up per-player hologram interaction state and transient placement reservations when a player quits.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(final PlayerQuitEvent event) {
        final java.util.UUID playerId = event.getPlayer().getUniqueId();
        hologramService.removePlayer(playerId);
        service.removePlayer(playerId);
        final AetheryteModelService models = service.modelService();
        if (models != null) {
            models.removePlayer(event.getPlayer());
        }
    }

    /**
     * Cancels an in-progress warp cast if the player changes coordinates (head rotation is allowed) (#65).
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerMove(final PlayerMoveEvent event) {
        final Player player = event.getPlayer();
        final java.util.UUID playerId = player.getUniqueId();
        if (playerId == null || !service.isCasting(playerId)) {
            return;
        }
        final Location from = event.getFrom();
        final Location to = event.getTo();
        if (to == null) {
            return;
        }
        if (hasCoordinateChanged(from, to)) {
            service.onPlayerMoveDuringCast(player);
        }
    }

    /**
     * Cancels an in-progress warp cast if the player takes damage (#65).
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDamage(final EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        final java.util.UUID playerId = player.getUniqueId();
        if (playerId == null || !service.isCasting(playerId)) {
            return;
        }
        service.onPlayerDamageDuringCast(player);
    }

    /**
     * Cancels an in-progress warp cast if the player dies (#65).
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(final PlayerDeathEvent event) {
        final Player player = event.getEntity();
        final java.util.UUID playerId = player.getUniqueId();
        if (playerId == null || !service.isCasting(playerId)) {
            return;
        }
        service.cancelCast(player, AetheryteService.CastCancelReason.DIED);
    }

    /**
     * Cancels an in-progress warp cast when interacting with non-Aetheryte blocks or using items in air if enabled.
     * Note: {@code ignoreCancelled} is intentionally omitted because Bukkit marks {@code RIGHT_CLICK_AIR} as cancelled by default.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerInteractCastCancel(final PlayerInteractEvent event) {
        final Action action = event.getAction();
        final boolean validInteract = switch (action) {
            case RIGHT_CLICK_BLOCK -> event.useInteractedBlock() != Event.Result.DENY
                    || (event.getItem() != null && event.useItemInHand() != Event.Result.DENY);
            case RIGHT_CLICK_AIR -> event.useItemInHand() != Event.Result.DENY;
            default -> false;
        };
        if (validInteract) {
            handleInteractDuringCast(event.getPlayer());
        }
    }

    /**
     * Cancels an in-progress warp cast if the player breaks another block and {@code cancel.on-interact} is enabled.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreakDuringCast(final BlockBreakEvent event) {
        handleInteractDuringCast(event.getPlayer());
    }

    /**
     * Cancels an in-progress warp cast if the player places another block and {@code cancel.on-interact} is enabled.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlaceDuringCast(final BlockPlaceEvent event) {
        handleInteractDuringCast(event.getPlayer());
    }

    /**
     * Cancels an in-progress warp cast if the player attacks another entity and {@code cancel.on-interact} is enabled.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerAttackEntityDuringCast(final PrePlayerAttackEntityEvent event) {
        handleInteractDuringCast(event.getPlayer());
    }

    /**
     * Cancels an in-progress warp cast if the player damages another entity and {@code cancel.on-interact} is enabled.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDamageByEntityDuringCast(final EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player attacker && !attacker.equals(event.getEntity())) {
            handleInteractDuringCast(attacker);
        }
    }

    /**
     * Cancels an in-progress warp cast if the player right-clicks another entity and {@code cancel.on-interact} is enabled.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerInteractEntityDuringCast(final PlayerInteractEntityEvent event) {
        handleInteractDuringCast(event.getPlayer());
    }

    /**
     * Cancels an in-progress warp cast if the player manipulates an armor stand and {@code cancel.on-interact} is enabled.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerArmorStandManipulateDuringCast(final PlayerArmorStandManipulateEvent event) {
        handleInteractDuringCast(event.getPlayer());
    }

    private void handleInteractDuringCast(final Player player) {
        final java.util.UUID playerId = player.getUniqueId();
        if (playerId != null && service.isCasting(playerId)) {
            service.onPlayerInteractDuringCast(player);
        }
    }

    private static boolean hasCoordinateChanged(final Location from, final Location to) {
        if (!Objects.equals(from.getWorld(), to.getWorld())) {
            return true;
        }
        final double dx = from.getX() - to.getX();
        final double dy = from.getY() - to.getY();
        final double dz = from.getZ() - to.getZ();
        return (dx * dx) + (dy * dy) + (dz * dz) > 0.0025;
    }

    /**
     * Spawns client-side visuals for Aetherytes when chunks load on the client (#49).
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChunkLoad(final PlayerChunkLoadEvent event) {
        final Chunk chunk = event.getChunk();
        if (chunk == null) {
            return;
        }
        final World world = chunk.getWorld();
        if (world == null) {
            return;
        }
        final List<Aetheryte> aetherytes = registry.getByChunk(world.getUID(), chunk.getX(), chunk.getZ());
        if (aetherytes.isEmpty()) {
            return;
        }
        final Player player = event.getPlayer();
        if (player == null || !player.isOnline()) {
            return;
        }
        player.getScheduler().run(plugin, task -> {
            if (!player.isOnline() || !player.getWorld().getUID().equals(world.getUID())) {
                return;
            }
            for (final Aetheryte aetheryte : aetherytes) {
                hologramService.showAetheryteToPlayer(player, aetheryte);
                final AetheryteModelService models = service.modelService();
                if (models != null) {
                    models.showAetheryteToPlayer(player, aetheryte);
                }
            }
        }, null);
    }

    /**
     * Hides client-side visuals for Aetherytes when chunks unload on the client.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChunkUnload(final PlayerChunkUnloadEvent event) {
        final Chunk chunk = event.getChunk();
        if (chunk == null) {
            return;
        }
        final World world = chunk.getWorld();
        if (world == null) {
            return;
        }
        final List<Aetheryte> aetherytes = registry.getByChunk(world.getUID(), chunk.getX(), chunk.getZ());
        if (aetherytes.isEmpty()) {
            return;
        }
        final Player player = event.getPlayer();
        if (player == null || !player.isOnline()) {
            return;
        }
        player.getScheduler().run(plugin, task -> {
            for (final Aetheryte aetheryte : aetherytes) {
                hologramService.hideAetheryteFromPlayer(player, aetheryte);
                final AetheryteModelService models = service.modelService();
                if (models != null) {
                    models.hideAetheryteFromPlayer(player, aetheryte);
                }
            }
        }, null);
    }

    /**
     * Schedules a delayed hologram and external model refresh on the player's entity scheduler.
     */
    private void scheduleHologramRefresh(final Player player) {
        if (!player.isOnline()) {
            return;
        }
        final World world = player.getWorld();
        if (world != null) {
            service.refreshPlayerVisuals(player, world);
        }
    }

    /**
     * Removes any registered Aetheryte blocks from an explosion's block list.
     */
    private void protectExplosionBlocks(final List<Block> blocks) {
        blocks.removeIf(block -> registry.getByPosition(block.getWorld(), block.getX(), block.getY(), block.getZ()).isPresent());
    }

    /**
     * Checks whether the given block has a native right-click interaction (e.g. chest, door, button).
     */
    @SuppressWarnings("deprecation")
    private static boolean isInteractableBlock(final Block block) {
        return block.getType().isInteractable();
    }

    /**
     * Checks whether any block in the list is a registered Aetheryte.
     */
    private boolean containsAetheryte(final List<Block> blocks) {
        for (final Block block : blocks) {
            if (registry.getByPosition(block.getWorld(), block.getX(), block.getY(), block.getZ()).isPresent()) {
                return true;
            }
        }
        return false;
    }
}
