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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.NettyManager;
import com.github.retrooper.packetevents.netty.buffer.ByteBufAllocationOperator;
import com.github.retrooper.packetevents.netty.buffer.ByteBufOperator;
import com.github.retrooper.packetevents.netty.channel.ChannelOperator;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import com.github.retrooper.packetevents.util.LogManager;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEntityAction;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerAbilities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.Property;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.PropertyModifier;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class PacketEventsCastImmobilizeServiceTest {

    private @Nullable PacketEventsAPI<?> previousApi;
    private List<PacketWrapper<?>> sentPackets;
    private Map<com.github.retrooper.packetevents.protocol.attribute.Attribute, AttributeInstance> mockedAttributes;
    private PacketEventsCastImmobilizeService service;
    private Player player;
    private UUID playerId;

    @BeforeEach
    void setUp() {
        previousApi = PacketEvents.getAPI();
        final PacketEventsAPI<?> mockApi = mock(PacketEventsAPI.class);
        final ServerManager mockServerManager = mock(ServerManager.class);
        when(mockServerManager.getVersion()).thenReturn(ServerVersion.getLatest());
        when(mockApi.getSettings()).thenReturn(new PacketEventsSettings());
        when(mockApi.getServerManager()).thenReturn(mockServerManager);
        when(mockApi.getLogManager()).thenReturn(mock(LogManager.class));
        PacketEvents.setAPI(mockApi);

        mockedAttributes = new HashMap<>();
        final List<PacketEventsCastImmobilizeService.AttributeMapping> testMappings = List.of(
                new PacketEventsCastImmobilizeService.AttributeMapping(
                        p -> mockedAttributes.get(Attributes.MOVEMENT_SPEED),
                        Attributes.MOVEMENT_SPEED,
                        0.1,
                        PacketEventsCastImmobilizeService.FROZEN_MOVEMENT_SPEED
                ),
                new PacketEventsCastImmobilizeService.AttributeMapping(
                        p -> mockedAttributes.get(Attributes.JUMP_STRENGTH),
                        Attributes.JUMP_STRENGTH,
                        0.42,
                        0.0
                ),
                new PacketEventsCastImmobilizeService.AttributeMapping(
                        p -> mockedAttributes.get(Attributes.SNEAKING_SPEED),
                        Attributes.SNEAKING_SPEED,
                        0.3,
                        0.0
                ),
                new PacketEventsCastImmobilizeService.AttributeMapping(
                        p -> mockedAttributes.get(Attributes.WATER_MOVEMENT_EFFICIENCY),
                        Attributes.WATER_MOVEMENT_EFFICIENCY,
                        0.0,
                        0.0
                ),
                new PacketEventsCastImmobilizeService.AttributeMapping(
                        p -> mockedAttributes.get(Attributes.FLYING_SPEED),
                        Attributes.FLYING_SPEED,
                        0.4,
                        0.0
                )
        );

        sentPackets = new ArrayList<>();
        service = new PacketEventsCastImmobilizeService((p, wrapper) -> sentPackets.add(wrapper), () -> testMappings);

        playerId = UUID.randomUUID();
        player = mock(Player.class);
        final World world = mock(World.class);
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.isOnline()).thenReturn(true);
        when(player.getEntityId()).thenReturn(42);
        when(player.getLocation()).thenReturn(new org.bukkit.Location(world, 10.5, 64.0, -20.25, 90.0f, 15.0f));
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(player.isMarkedInvulnerable()).thenReturn(false);
        when(player.isFlying()).thenReturn(false);
        when(player.getAllowFlight()).thenReturn(false);
        when(player.getFlySpeed()).thenReturn(0.1f);
        when(player.getWalkSpeed()).thenReturn(0.2f);
        when(player.getVelocity()).thenReturn(new Vector(0.25, 0.42, -0.1));

        mockAttribute(Attributes.MOVEMENT_SPEED, 0.1, List.of(
                new AttributeModifier(
                        new NamespacedKey("test", "swiftness"),
                        0.2,
                        AttributeModifier.Operation.MULTIPLY_SCALAR_1
                )
        ));
        mockAttribute(Attributes.JUMP_STRENGTH, 0.42, List.of());
        mockAttribute(Attributes.SNEAKING_SPEED, 0.3, List.of());
        mockAttribute(Attributes.WATER_MOVEMENT_EFFICIENCY, 0.0, List.of());
        mockAttribute(Attributes.FLYING_SPEED, 0.4, List.of());
    }

    @AfterEach
    void tearDown() {
        PacketEvents.setAPI(previousApi);
    }

    private void mockAttribute(
            final com.github.retrooper.packetevents.protocol.attribute.Attribute attribute,
            final double baseValue,
            final List<AttributeModifier> modifiers
    ) {
        final AttributeInstance instance = mock(AttributeInstance.class);
        when(instance.getBaseValue()).thenReturn(baseValue);
        when(instance.getModifiers()).thenReturn(modifiers);
        mockedAttributes.put(attribute, instance);
    }

    @Test
    void immobilizeFreezesMovementAttributesWithoutZoomAndReleaseRestoresSnapshot() {
        service.immobilize(player);

        assertThat(service.isImmobilized(playerId)).isTrue();
        assertThat(sentPackets).hasSize(3);

        final WrapperPlayServerUpdateAttributes frozenAttrs = (WrapperPlayServerUpdateAttributes) sentPackets.get(0);
        assertThat(frozenAttrs.getEntityId()).isEqualTo(42);
        assertThat(frozenAttrs.getProperties())
                .anySatisfy(p -> {
                    assertThat(p.getAttribute()).isEqualTo(Attributes.MOVEMENT_SPEED);
                    assertThat(p.getValue()).isEqualTo(PacketEventsCastImmobilizeService.FROZEN_MOVEMENT_SPEED);
                    assertThat(p.getModifiers()).isEmpty();
                })
                .anySatisfy(p -> {
                    assertThat(p.getAttribute()).isEqualTo(Attributes.JUMP_STRENGTH);
                    assertThat(p.getValue()).isZero();
                });

        final WrapperPlayServerPlayerAbilities frozenAbilities = (WrapperPlayServerPlayerAbilities) sentPackets.get(1);
        assertThat(frozenAbilities.getFlySpeed()).isZero();
        assertThat(frozenAbilities.getFOVModifier()).isEqualTo(PacketEventsCastImmobilizeService.FROZEN_FOV_MODIFIER);

        final WrapperPlayServerEntityVelocity zeroVel = (WrapperPlayServerEntityVelocity) sentPackets.get(2);
        assertThat(zeroVel.getVelocity().getX()).isZero();
        assertThat(zeroVel.getVelocity().getY()).isZero();
        assertThat(zeroVel.getVelocity().getZ()).isZero();

        sentPackets.clear();
        service.release(player);

        assertThat(service.isImmobilized(playerId)).isFalse();
        assertThat(sentPackets).hasSize(2);

        final WrapperPlayServerUpdateAttributes restoredAttrs = (WrapperPlayServerUpdateAttributes) sentPackets.get(0);
        assertThat(restoredAttrs.getProperties())
                .anySatisfy(p -> {
                    assertThat(p.getAttribute()).isEqualTo(Attributes.MOVEMENT_SPEED);
                    assertThat(p.getValue()).isEqualTo(0.1);
                    assertThat(p.getModifiers()).hasSize(1);
                    assertThat(p.getModifiers().getFirst().getName()).isEqualTo(new ResourceLocation("test", "swiftness"));
                    assertThat(p.getModifiers().getFirst().getAmount()).isEqualTo(0.2);
                })
                .anySatisfy(p -> {
                    assertThat(p.getAttribute()).isEqualTo(Attributes.JUMP_STRENGTH);
                    assertThat(p.getValue()).isEqualTo(0.42);
                });

        final WrapperPlayServerPlayerAbilities restoredAbilities = (WrapperPlayServerPlayerAbilities) sentPackets.get(1);
        assertThat(restoredAbilities.getFlySpeed()).isEqualTo(0.05f);
        assertThat(restoredAbilities.getFOVModifier()).isEqualTo(0.1f);
    }

    @Test
    void clampClientPositionBlocksHorizontalAndUpwardMovementWhileAllowingGravityAndRotation() {
        service.immobilize(player);

        // Attempt horizontal + jump move while rotating head
        final Location moveUp = new Location(new Vector3d(11.2, 64.42, -19.8), 120.0f, -30.0f);
        assertThat(service.clampClientPosition(playerId, moveUp)).isTrue();
        assertThat(moveUp.getPosition()).isEqualTo(new Vector3d(10.5, 64.0, -20.25));
        assertThat(moveUp.getYaw()).isEqualTo(120.0f);
        assertThat(moveUp.getPitch()).isEqualTo(-30.0f);

        // Gravity downward is permitted and updates anchorY
        final Location fallDown = new Location(new Vector3d(10.7, 63.5, -20.0), 120.0f, -30.0f);
        assertThat(service.clampClientPosition(playerId, fallDown)).isTrue();
        assertThat(fallDown.getPosition()).isEqualTo(new Vector3d(10.5, 63.5, -20.25));

        // Pure rotation at updated anchor is untouched
        final Location stationary = new Location(new Vector3d(10.5, 63.5, -20.25), 140.0f, 10.0f);
        assertThat(service.clampClientPosition(playerId, stationary)).isFalse();
    }

    @Test
    void externalDisplacementGraceWindowPassesThroughKnockbackAndUpdatesAnchor() {
        service.immobilize(player);
        service.markExternalDisplacement(playerId);

        final Location knockedBack = new Location(new Vector3d(12.0, 64.3, -18.5), 0.0f, 0.0f);
        assertThat(service.clampClientPosition(playerId, knockedBack)).isFalse();
        assertThat(knockedBack.getPosition()).isEqualTo(new Vector3d(12.0, 64.3, -18.5));
    }

    @Test
    void interceptOutgoingPacketsRefreezesMidCastUpdatesAndRestoresLatestOnRelease() {
        service.immobilize(player);
        sentPackets.clear();

        final List<Property> serverUpdate = new ArrayList<>();
        serverUpdate.add(new Property(
                Attributes.MOVEMENT_SPEED,
                0.15,
                List.of(new PropertyModifier(new ResourceLocation("test", "boots"), 0.05, PropertyModifier.Operation.ADDITION))
        ));

        assertThat(service.interceptOutgoingAttributes(playerId, 42, serverUpdate)).isTrue();
        assertThat(serverUpdate.getFirst().getValue()).isEqualTo(PacketEventsCastImmobilizeService.FROZEN_MOVEMENT_SPEED);
        assertThat(serverUpdate.getFirst().getModifiers()).isEmpty();

        // Attributes for other entities or other recipients must not be intercepted
        final List<Property> otherEntityUpdate = new ArrayList<>(List.of(new Property(Attributes.MOVEMENT_SPEED, 0.25, List.of())));
        assertThat(service.interceptOutgoingAttributes(playerId, 999, otherEntityUpdate)).isFalse();
        assertThat(otherEntityUpdate.getFirst().getValue()).isEqualTo(0.25);

        final WrapperPlayServerPlayerAbilities abilitiesUpdate = new WrapperPlayServerPlayerAbilities(
                false, true, true, false, 0.08f, 0.12f
        );
        assertThat(service.interceptOutgoingAbilities(playerId, abilitiesUpdate)).isTrue();
        assertThat(abilitiesUpdate.getFlySpeed()).isZero();
        assertThat(abilitiesUpdate.getFOVModifier()).isEqualTo(PacketEventsCastImmobilizeService.FROZEN_FOV_MODIFIER);

        service.release(player);
        final WrapperPlayServerUpdateAttributes restoredAttrs = (WrapperPlayServerUpdateAttributes) sentPackets.get(0);
        assertThat(restoredAttrs.getProperties())
                .anySatisfy(p -> {
                    assertThat(p.getAttribute()).isEqualTo(Attributes.MOVEMENT_SPEED);
                    assertThat(p.getValue()).isEqualTo(0.15);
                    assertThat(p.getModifiers()).hasSize(1);
                });
        final WrapperPlayServerPlayerAbilities restoredAbilities = (WrapperPlayServerPlayerAbilities) sentPackets.get(1);
        assertThat(restoredAbilities.isFlying()).isTrue();
        assertThat(restoredAbilities.getFlySpeed()).isEqualTo(0.08f);
        assertThat(restoredAbilities.getFOVModifier()).isEqualTo(0.12f);
    }

    @Test
    void shouldCancelSprintActionOnlyWhileImmobilized() {
        assertThat(service.shouldCancelEntityAction(playerId, WrapperPlayClientEntityAction.Action.START_SPRINTING)).isFalse();

        service.immobilize(player);
        assertThat(service.shouldCancelEntityAction(playerId, WrapperPlayClientEntityAction.Action.START_SPRINTING)).isTrue();
        assertThat(service.shouldCancelEntityAction(playerId, WrapperPlayClientEntityAction.Action.START_SNEAKING)).isFalse();
    }

    @Test
    void detectsExternalDisplacementVelocityIncludingPureUpwardKnockback() {
        assertThat(PacketEventsCastImmobilizeService.isExternalDisplacementVelocity(new Vector3d(0.0, 0.0, 0.0))).isFalse();
        assertThat(PacketEventsCastImmobilizeService.isExternalDisplacementVelocity(new Vector3d(0.0, -0.4, 0.0))).isFalse();
        assertThat(PacketEventsCastImmobilizeService.isExternalDisplacementVelocity(new Vector3d(0.0, 0.35, 0.0))).isTrue();
        assertThat(PacketEventsCastImmobilizeService.isExternalDisplacementVelocity(new Vector3d(0.2, 0.0, 0.0))).isTrue();
        assertThat(PacketEventsCastImmobilizeService.isExternalDisplacementVelocity(new Vector3d(0.0, 0.0, -0.2))).isTrue();
    }

    @Test
    void shouldCancelFlightAbilitiesOnlyWhileImmobilized() {
        assertThat(service.shouldCancelFlightAbilities(playerId)).isFalse();

        service.immobilize(player);
        assertThat(service.shouldCancelFlightAbilities(playerId)).isTrue();

        service.release(player);
        assertThat(service.shouldCancelFlightAbilities(playerId)).isFalse();
    }

    @Test
    void doesNotInterceptOutgoingPacketsAfterRelease() {
        service.immobilize(player);
        service.release(player);
        sentPackets.clear();

        final List<Property> updateAfterRelease = new ArrayList<>(
                List.of(new Property(Attributes.MOVEMENT_SPEED, 0.2, List.of()))
        );
        assertThat(service.interceptOutgoingAttributes(playerId, 42, updateAfterRelease)).isFalse();
        assertThat(updateAfterRelease.getFirst().getValue()).isEqualTo(0.2);

        final WrapperPlayServerPlayerAbilities abilitiesAfterRelease = new WrapperPlayServerPlayerAbilities(
                false, false, true, false, 0.07f, 0.14f
        );
        assertThat(service.interceptOutgoingAbilities(playerId, abilitiesAfterRelease)).isFalse();
        assertThat(abilitiesAfterRelease.getFlySpeed()).isEqualTo(0.07f);
        assertThat(abilitiesAfterRelease.getFOVModifier()).isEqualTo(0.14f);

        // Calling immobilize cleanly re-registers a new session
        service.immobilize(player);
        assertThat(service.isImmobilized(playerId)).isTrue();
    }

    @Test
    void handlePacketSendSkipsDecodingWhenNoSessionIsActive() {
        final User idleUser = mock(User.class);
        when(idleUser.getUUID()).thenReturn(UUID.randomUUID());

        for (final PacketType.Play.Server packetType : List.of(
                PacketType.Play.Server.UPDATE_ATTRIBUTES,
                PacketType.Play.Server.PLAYER_ABILITIES,
                PacketType.Play.Server.ENTITY_VELOCITY
        )) {
            final PacketSendEvent event = mock(PacketSendEvent.class);
            when(event.getUser()).thenReturn(idleUser);
            when(event.getPacketType()).thenReturn(packetType);

            service.handlePacketSend(event);

            verify(event, never()).getByteBuf();
            verify(event, never()).setLastUsedWrapper(any());
            verify(event, never()).markForReEncode(anyBoolean());
        }
    }

    @Test
    void handlePacketSendSkipsDecodingForIdlePlayerWhenAnotherPlayerIsImmobilized() {
        service.immobilize(player);

        final User idleUser = mock(User.class);
        when(idleUser.getUUID()).thenReturn(UUID.randomUUID());

        for (final PacketType.Play.Server packetType : List.of(
                PacketType.Play.Server.UPDATE_ATTRIBUTES,
                PacketType.Play.Server.PLAYER_ABILITIES,
                PacketType.Play.Server.ENTITY_VELOCITY
        )) {
            final PacketSendEvent event = mock(PacketSendEvent.class);
            when(event.getUser()).thenReturn(idleUser);
            when(event.getPacketType()).thenReturn(packetType);

            service.handlePacketSend(event);

            verify(event, never()).getByteBuf();
            verify(event, never()).setLastUsedWrapper(any());
            verify(event, never()).markForReEncode(anyBoolean());
        }
    }

    @Test
    void handlePacketSendExitsSafelyForNullUserOrNullUuid() {
        service.immobilize(player);

        final PacketSendEvent nullUserEvent = mock(PacketSendEvent.class);
        when(nullUserEvent.getUser()).thenReturn(null);
        when(nullUserEvent.getPacketType()).thenReturn(PacketType.Play.Server.ENTITY_VELOCITY);
        service.handlePacketSend(nullUserEvent);
        verify(nullUserEvent, never()).getByteBuf();
        verify(nullUserEvent, never()).markForReEncode(anyBoolean());

        final User nullUuidUser = mock(User.class);
        when(nullUuidUser.getUUID()).thenReturn(null);
        final PacketSendEvent nullUuidEvent = mock(PacketSendEvent.class);
        when(nullUuidEvent.getUser()).thenReturn(nullUuidUser);
        when(nullUuidEvent.getPacketType()).thenReturn(PacketType.Play.Server.UPDATE_ATTRIBUTES);
        service.handlePacketSend(nullUuidEvent);
        verify(nullUuidEvent, never()).getByteBuf();
        verify(nullUuidEvent, never()).markForReEncode(anyBoolean());
    }

    @Test
    void handlePacketSendStillProcessesActiveSessionPackets() {
        service.immobilize(player);

        final User activeUser = mock(User.class);
        when(activeUser.getUUID()).thenReturn(playerId);
        final PacketSendEvent teleportEvent = mock(PacketSendEvent.class);
        when(teleportEvent.getUser()).thenReturn(activeUser);
        when(teleportEvent.getPacketType()).thenReturn(PacketType.Play.Server.PLAYER_POSITION_AND_LOOK);

        service.handlePacketSend(teleportEvent);

        final Location displaced = new Location(new Vector3d(15.0, 65.0, -15.0), 0.0f, 0.0f);
        assertThat(service.clampClientPosition(playerId, displaced)).isFalse();
        assertThat(displaced.getPosition()).isEqualTo(new Vector3d(15.0, 65.0, -15.0));
    }

    @Test
    @Tag("performance")
    void benchmarkHandlePacketSendForIdlePlayersWithZeroAndOneActiveCast() {
        final AtomicLong bufferReadCount = new AtomicLong();
        final CountingByteBufOperator byteBufOperator = new CountingByteBufOperator(bufferReadCount);
        final NettyManager nettyManager = new NettyManager() {
            @Override
            public ChannelOperator getChannelOperator() {
                throw new UnsupportedOperationException();
            }

            @Override
            public ByteBufOperator getByteBufOperator() {
                return byteBufOperator;
            }

            @Override
            public ByteBufAllocationOperator getByteBufAllocationOperator() {
                throw new UnsupportedOperationException();
            }
        };
        final PacketEventsAPI<?> benchApi = mock(PacketEventsAPI.class, withSettings().stubOnly());
        final ServerManager benchServerManager = mock(ServerManager.class, withSettings().stubOnly());
        when(benchServerManager.getVersion()).thenReturn(ServerVersion.getLatest());
        when(benchApi.getSettings()).thenReturn(new PacketEventsSettings());
        when(benchApi.getServerManager()).thenReturn(benchServerManager);
        when(benchApi.getLogManager()).thenReturn(mock(LogManager.class, withSettings().stubOnly()));
        when(benchApi.getNettyManager()).thenReturn(nettyManager);
        PacketEvents.setAPI(benchApi);

        final ServerVersion serverVersion = ServerVersion.getLatest();
        final ClientVersion clientVersion = serverVersion.toClientVersion();

        final byte[] velocityPayload = serializePacket(
                new WrapperPlayServerEntityVelocity(999, new Vector3d(0.25, 0.35, -0.15)),
                serverVersion,
                clientVersion
        );
        final byte[] attributesPayload = serializePacket(
                new WrapperPlayServerUpdateAttributes(999, List.of(
                        new Property(Attributes.MOVEMENT_SPEED, 0.1, List.of(
                                new PropertyModifier(
                                        new ResourceLocation("test", "swiftness"),
                                        0.2,
                                        PropertyModifier.Operation.ADDITION
                                )
                        )),
                        new Property(Attributes.JUMP_STRENGTH, 0.42, List.of())
                )),
                serverVersion,
                clientVersion
        );

        final User idleUser = mock(User.class, withSettings().stubOnly());
        when(idleUser.getUUID()).thenReturn(UUID.randomUUID());
        when(idleUser.getClientVersion()).thenReturn(clientVersion);

        final ByteArrayBuf velocityBuf = new ByteArrayBuf(velocityPayload);
        final ByteArrayBuf attributesBuf = new ByteArrayBuf(attributesPayload);

        final PacketSendEvent velocityEvent = mockSendEvent(
                idleUser, PacketType.Play.Server.ENTITY_VELOCITY, serverVersion, clientVersion, velocityBuf, bufferReadCount
        );
        final PacketSendEvent attributesEvent = mockSendEvent(
                idleUser, PacketType.Play.Server.UPDATE_ATTRIBUTES, serverVersion, clientVersion, attributesBuf, bufferReadCount
        );

        final int warmupIterations = 2_000;
        final int batchPairs = 50_000;

        // Scenario 1: Zero active casts
        for (int i = 0; i < warmupIterations; i++) {
            velocityBuf.resetForRead();
            attributesBuf.resetForRead();
            service.handlePacketSend(velocityEvent);
            service.handlePacketSend(attributesEvent);
        }
        bufferReadCount.set(0L);
        final long zeroCastStartNs = System.nanoTime();
        for (int i = 0; i < batchPairs; i++) {
            velocityBuf.resetForRead();
            attributesBuf.resetForRead();
            service.handlePacketSend(velocityEvent);
            service.handlePacketSend(attributesEvent);
        }
        final long zeroCastElapsedNs = System.nanoTime() - zeroCastStartNs;
        final long zeroCastBufferReads = bufferReadCount.get();

        // Scenario 2: One unrelated active cast
        service.immobilize(player);
        for (int i = 0; i < warmupIterations; i++) {
            velocityBuf.resetForRead();
            attributesBuf.resetForRead();
            service.handlePacketSend(velocityEvent);
            service.handlePacketSend(attributesEvent);
        }
        bufferReadCount.set(0L);
        final long oneCastStartNs = System.nanoTime();
        for (int i = 0; i < batchPairs; i++) {
            velocityBuf.resetForRead();
            attributesBuf.resetForRead();
            service.handlePacketSend(velocityEvent);
            service.handlePacketSend(attributesEvent);
        }
        final long oneCastElapsedNs = System.nanoTime() - oneCastStartNs;
        final long oneCastBufferReads = bufferReadCount.get();

        System.out.printf(
                Locale.US,
                "[handlePacketSend idle batch=%d events] zeroActiveCasts: %.3f ms, bufferReads=%d | oneUnrelatedCast: %.3f ms, bufferReads=%d%n",
                batchPairs * 2,
                zeroCastElapsedNs / 1_000_000.0,
                zeroCastBufferReads,
                oneCastElapsedNs / 1_000_000.0,
                oneCastBufferReads
        );

        assertThat(zeroCastBufferReads).isZero();
        assertThat(oneCastBufferReads).isZero();
    }

    private static byte[] serializePacket(
            final PacketWrapper<?> wrapper,
            final ServerVersion serverVersion,
            final ClientVersion clientVersion
    ) {
        final ByteArrayBuf out = new ByteArrayBuf(256);
        wrapper.setServerVersion(serverVersion);
        wrapper.setClientVersion(clientVersion);
        wrapper.buffer = out;
        wrapper.write();
        return out.toWrittenBytes();
    }

    private static PacketSendEvent mockSendEvent(
            final User user,
            final PacketType.Play.Server packetType,
            final ServerVersion serverVersion,
            final ClientVersion clientVersion,
            final ByteArrayBuf buf,
            final AtomicLong bufferReadCount
    ) {
        final int packetId = packetType.getId(clientVersion);
        final PacketSendEvent event = mock(PacketSendEvent.class, withSettings().stubOnly());
        when(event.getUser()).thenReturn(user);
        when(event.getPacketType()).thenReturn(packetType);
        when(event.getPacketId()).thenReturn(packetId);
        when(event.getServerVersion()).thenReturn(serverVersion);
        when(event.getByteBuf()).thenAnswer(invocation -> {
            bufferReadCount.incrementAndGet();
            return buf;
        });
        return event;
    }

    private static final class ByteArrayBuf {
        private byte[] data;
        private int readerIndex;
        private int writerIndex;
        private int markedReaderIndex;
        private int markedWriterIndex;

        ByteArrayBuf(final int initialCapacity) {
            this.data = new byte[initialCapacity];
        }

        ByteArrayBuf(final byte[] payload) {
            this.data = payload.clone();
            this.writerIndex = payload.length;
        }

        void resetForRead() {
            this.readerIndex = 0;
        }

        byte[] toWrittenBytes() {
            return Arrays.copyOf(data, writerIndex);
        }

        void ensureWritable(final int bytes) {
            if (writerIndex + bytes > data.length) {
                data = Arrays.copyOf(data, Math.max(data.length * 2, writerIndex + bytes));
            }
        }
    }

    private static final class CountingByteBufOperator implements ByteBufOperator {
        private final AtomicLong readCount;

        CountingByteBufOperator(final AtomicLong readCount) {
            this.readCount = readCount;
        }

        private static ByteArrayBuf buf(final Object buffer) {
            return (ByteArrayBuf) buffer;
        }

        @Override
        public int capacity(final Object buffer) {
            return buf(buffer).data.length;
        }

        @Override
        public Object capacity(final Object buffer, final int capacity) {
            final ByteArrayBuf b = buf(buffer);
            b.data = Arrays.copyOf(b.data, capacity);
            return b;
        }

        @Override
        public int readerIndex(final Object buffer) {
            return buf(buffer).readerIndex;
        }

        @Override
        public Object readerIndex(final Object buffer, final int readerIndex) {
            buf(buffer).readerIndex = readerIndex;
            return buffer;
        }

        @Override
        public int writerIndex(final Object buffer) {
            return buf(buffer).writerIndex;
        }

        @Override
        public Object writerIndex(final Object buffer, final int writerIndex) {
            buf(buffer).writerIndex = writerIndex;
            return buffer;
        }

        @Override
        public int readableBytes(final Object buffer) {
            final ByteArrayBuf b = buf(buffer);
            return b.writerIndex - b.readerIndex;
        }

        @Override
        public int writableBytes(final Object buffer) {
            final ByteArrayBuf b = buf(buffer);
            return b.data.length - b.writerIndex;
        }

        @Override
        public Object clear(final Object buffer) {
            final ByteArrayBuf b = buf(buffer);
            b.readerIndex = 0;
            b.writerIndex = 0;
            return b;
        }

        @Override
        public byte readByte(final Object buffer) {
            readCount.incrementAndGet();
            final ByteArrayBuf b = buf(buffer);
            return b.data[b.readerIndex++];
        }

        @Override
        public short readShort(final Object buffer) {
            readCount.incrementAndGet();
            final ByteArrayBuf b = buf(buffer);
            final int v = ((b.data[b.readerIndex] & 0xFF) << 8) | (b.data[b.readerIndex + 1] & 0xFF);
            b.readerIndex += 2;
            return (short) v;
        }

        @Override
        public int readMedium(final Object buffer) {
            readCount.incrementAndGet();
            final ByteArrayBuf b = buf(buffer);
            final int v = ((b.data[b.readerIndex] & 0xFF) << 16)
                    | ((b.data[b.readerIndex + 1] & 0xFF) << 8)
                    | (b.data[b.readerIndex + 2] & 0xFF);
            b.readerIndex += 3;
            return v;
        }

        @Override
        public int readInt(final Object buffer) {
            readCount.incrementAndGet();
            final ByteArrayBuf b = buf(buffer);
            final int v = ((b.data[b.readerIndex] & 0xFF) << 24)
                    | ((b.data[b.readerIndex + 1] & 0xFF) << 16)
                    | ((b.data[b.readerIndex + 2] & 0xFF) << 8)
                    | (b.data[b.readerIndex + 3] & 0xFF);
            b.readerIndex += 4;
            return v;
        }

        @Override
        public long readUnsignedInt(final Object buffer) {
            return Integer.toUnsignedLong(readInt(buffer));
        }

        @Override
        public long readLong(final Object buffer) {
            readCount.incrementAndGet();
            final ByteArrayBuf b = buf(buffer);
            long v = 0L;
            for (int i = 0; i < 8; i++) {
                v = (v << 8) | (b.data[b.readerIndex++] & 0xFFL);
            }
            return v;
        }

        @Override
        public void writeByte(final Object buffer, final int value) {
            final ByteArrayBuf b = buf(buffer);
            b.ensureWritable(1);
            b.data[b.writerIndex++] = (byte) value;
        }

        @Override
        public void writeShort(final Object buffer, final int value) {
            final ByteArrayBuf b = buf(buffer);
            b.ensureWritable(2);
            b.data[b.writerIndex++] = (byte) (value >>> 8);
            b.data[b.writerIndex++] = (byte) value;
        }

        @Override
        public void writeShortLE(final Object buffer, final int value) {
            final ByteArrayBuf b = buf(buffer);
            b.ensureWritable(2);
            b.data[b.writerIndex++] = (byte) value;
            b.data[b.writerIndex++] = (byte) (value >>> 8);
        }

        @Override
        public void writeMedium(final Object buffer, final int value) {
            final ByteArrayBuf b = buf(buffer);
            b.ensureWritable(3);
            b.data[b.writerIndex++] = (byte) (value >>> 16);
            b.data[b.writerIndex++] = (byte) (value >>> 8);
            b.data[b.writerIndex++] = (byte) value;
        }

        @Override
        public void writeInt(final Object buffer, final int value) {
            final ByteArrayBuf b = buf(buffer);
            b.ensureWritable(4);
            b.data[b.writerIndex++] = (byte) (value >>> 24);
            b.data[b.writerIndex++] = (byte) (value >>> 16);
            b.data[b.writerIndex++] = (byte) (value >>> 8);
            b.data[b.writerIndex++] = (byte) value;
        }

        @Override
        public void writeLong(final Object buffer, final long value) {
            final ByteArrayBuf b = buf(buffer);
            b.ensureWritable(8);
            for (int i = 7; i >= 0; i--) {
                b.data[b.writerIndex++] = (byte) (value >>> (i * 8));
            }
        }

        @Override
        public Object getBytes(final Object buffer, final int index, final byte[] destination) {
            readCount.incrementAndGet();
            System.arraycopy(buf(buffer).data, index, destination, 0, destination.length);
            return buffer;
        }

        @Override
        public short getUnsignedByte(final Object buffer, final int index) {
            readCount.incrementAndGet();
            return (short) (buf(buffer).data[index] & 0xFF);
        }

        @Override
        public boolean isReadable(final Object buffer) {
            return readableBytes(buffer) > 0;
        }

        @Override
        public Object copy(final Object buffer) {
            return new ByteArrayBuf(buf(buffer).toWrittenBytes());
        }

        @Override
        public Object duplicate(final Object buffer) {
            return copy(buffer);
        }

        @Override
        public boolean hasArray(final Object buffer) {
            return true;
        }

        @Override
        public byte[] array(final Object buffer) {
            return buf(buffer).data;
        }

        @Override
        public Object retain(final Object buffer) {
            return buffer;
        }

        @Override
        public Object retainedDuplicate(final Object buffer) {
            return copy(buffer);
        }

        @Override
        public Object readSlice(final Object buffer, final int length) {
            final byte[] slice = new byte[length];
            readBytes(buffer, slice);
            return new ByteArrayBuf(slice);
        }

        @Override
        public Object readBytes(final Object buffer, final byte[] destination, final int destinationIndex, final int length) {
            readCount.incrementAndGet();
            final ByteArrayBuf b = buf(buffer);
            System.arraycopy(b.data, b.readerIndex, destination, destinationIndex, length);
            b.readerIndex += length;
            return buffer;
        }

        @Override
        public Object readBytes(final Object buffer, final int length) {
            return readSlice(buffer, length);
        }

        @Override
        public void readBytes(final Object buffer, final byte[] destination) {
            readBytes(buffer, destination, 0, destination.length);
        }

        @Override
        public Object writeBytes(final Object buffer, final Object src) {
            final ByteArrayBuf s = buf(src);
            return writeBytes(buffer, s.data, s.readerIndex, s.writerIndex - s.readerIndex);
        }

        @Override
        public Object writeBytes(final Object buffer, final byte[] bytes) {
            return writeBytes(buffer, bytes, 0, bytes.length);
        }

        @Override
        public Object writeBytes(final Object buffer, final byte[] bytes, final int offset, final int length) {
            final ByteArrayBuf b = buf(buffer);
            b.ensureWritable(length);
            System.arraycopy(bytes, offset, b.data, b.writerIndex, length);
            b.writerIndex += length;
            return buffer;
        }

        @Override
        public boolean release(final Object buffer) {
            return true;
        }

        @Override
        public int refCnt(final Object buffer) {
            return 1;
        }

        @Override
        public Object skipBytes(final Object buffer, final int length) {
            buf(buffer).readerIndex += length;
            return buffer;
        }

        @Override
        public String toString(final Object buffer, final int index, final int length, final Charset charset) {
            readCount.incrementAndGet();
            return new String(buf(buffer).data, index, length, charset);
        }

        @Override
        public Object markReaderIndex(final Object buffer) {
            final ByteArrayBuf b = buf(buffer);
            b.markedReaderIndex = b.readerIndex;
            return b;
        }

        @Override
        public Object resetReaderIndex(final Object buffer) {
            final ByteArrayBuf b = buf(buffer);
            b.readerIndex = b.markedReaderIndex;
            return b;
        }

        @Override
        public Object markWriterIndex(final Object buffer) {
            final ByteArrayBuf b = buf(buffer);
            b.markedWriterIndex = b.writerIndex;
            return b;
        }

        @Override
        public Object resetWriterIndex(final Object buffer) {
            final ByteArrayBuf b = buf(buffer);
            b.writerIndex = b.markedWriterIndex;
            return b;
        }

        @Override
        public Object allocateNewBuffer(final Object buffer) {
            return new ByteArrayBuf(256);
        }
    }
}
