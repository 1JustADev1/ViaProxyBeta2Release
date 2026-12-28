/*
 * This file is part of ViaProxyBeta2Release - https://github.com/ViaVersionAddons/ViaProxyBeta2Release
 * Copyright (C) 2024-2026 RK_01/RaphiMC and contributors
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
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package net.raphimc.b2rplugin.alpha;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufOutputStream;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.TooLongFrameException;

import java.io.DataOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/** Restricted experimental packet bridge. One instance is used per connection. */
final class Alpha126GameplayBridge {

    private final Set<Integer> visibleEntities = new HashSet<>();
    private final Set<Integer> playerEntities = new HashSet<>();
    private final Set<Integer> itemEntities = new HashSet<>();
    private final Set<Integer> objectEntities = new HashSet<>();
    private final Set<Integer> vehicleEntities = new HashSet<>();
    private final Alpha126InventoryView inventory = new Alpha126InventoryView();
    private Integer playerEntityId;
    private int alphaProtocol = 6;
    private int wireProtocol = 6;
    private int unsupportedWindowId = -1;
    private long windowGeneration;
    private byte dimension;

    boolean hasNoHandshake() {
        return this.wireProtocol == 13;
    }

    /** Returns a new owned frame, or null when the packet is intentionally suppressed. */
    ByteBuf toBeta(final ByteBuf alpha) {
        final int start = alpha.readerIndex();
        final int id = alpha.getUnsignedByte(start);
        return switch (id) {
            case 0x01 -> {
                final int protocol = alpha.getInt(start + 1);
                if ((protocol < 1 || protocol > 6) && protocol != 13 && protocol != 14) {
                    throw new UnsupportedAlphaVersionException();
                }
                this.wireProtocol = protocol;
                this.alphaProtocol = protocol == 13 || protocol == 14 ? 1 : protocol;
                this.inventory.setProtocol(this.alphaProtocol);
                yield this.alphaProtocol <= 2 ? Alpha126LoginCodec.toBetaShortLogin(alpha) : Alpha126LoginCodec.toBeta(alpha);
            }
            case 0x02, 0x03, 0xFF -> Alpha126LoginCodec.toBeta(alpha);
            case 0x00 -> copyFixed(alpha, 1);
            case 0x09 -> {
                requireLength(alpha, 1);
                yield this.alphaProtocol < 5 ? null : Unpooled.buffer(2).writeByte(0x09).writeByte(this.dimension);
            }
            case 0x0A -> copyFixed(alpha, 2);
            case 0x0B -> copyFixed(alpha, 34);
            case 0x0C -> copyFixed(alpha, 10);
            case 0x0D -> copyFixed(alpha, 42);
            case 0x05 -> {
                // Alpha sends a whole mutable client-side inventory. Until we
                // can safely reconcile it, stop inferring server hotbar slots.
                this.inventory.invalidateSelection();
                yield null;
            }
            case 0x07 -> {
                if (this.alphaProtocol <= 3) {
                    yield null;
                }
                if (this.alphaProtocol == 4) {
                    // Alpha 1.2.2 has no action field. Its intent cannot be
                    // inferred safely as either attack or interaction.
                    requireLength(alpha, 9);
                    yield null;
                }
                yield this.interact(alpha);
            }
            case 0x0E -> dig(alpha);
            case 0x0F -> this.alphaProtocol == 1 ? null : this.useItem(alpha);
            case 0x10 -> this.alphaProtocol == 1 ? null : this.selectItem(alpha);
            case 0x12 -> this.animation(alpha);
            // Unsupported inventory edits, drop packets and other features
            // must not be forwarded in an incompatible layout.
            default -> null;
        };
    }

    /** Whether Beta2Release has sent its login response for this connection. */
    boolean hasLoginResponse() {
        return this.playerEntityId != null;
    }

    /** Returns an owned corrective Alpha packet for an unsupported inventory edit. */
    ByteBuf reconcileInventory(final ByteBuf alpha) {
        return this.inventory.reconcileClientInventory(alpha);
    }

    long windowGeneration() {
        return this.windowGeneration;
    }

    /** Mark a still-current unsupported window as closed before notifying Beta. */
    boolean closeSuppressedWindow(final int windowId, final long generation) {
        if (this.unsupportedWindowId != windowId || this.windowGeneration != generation) {
            return false;
        }
        this.unsupportedWindowId = -1;
        this.windowGeneration++;
        this.inventory.invalidateSelection();
        return true;
    }

    /** Returns a new owned frame, or null when the packet cannot safely be shown. */
    ByteBuf toAlpha(final ByteBuf beta) {
        final int start = beta.readerIndex();
        final int id = beta.getUnsignedByte(start);
        return switch (id) {
            case 0x01 -> {
                if (this.alphaProtocol <= 2 && beta.getByte(beta.writerIndex() - 1) != 0) {
                    yield oldClientDisconnect();
                }
                final ByteBuf converted = this.alphaProtocol <= 2
                    ? Alpha126LoginCodec.toAlphaShortLogin(beta) : Alpha126LoginCodec.toAlpha(beta);
                this.dimension = beta.getByte(beta.writerIndex() - 1);
                this.visibleEntities.clear();
                this.playerEntities.clear();
                this.itemEntities.clear();
                this.objectEntities.clear();
                this.vehicleEntities.clear();
                this.inventory.clear();
                this.unsupportedWindowId = -1;
                this.windowGeneration++;
                this.playerEntityId = beta.getInt(start + 1);
                this.visibleEntities.add(this.playerEntityId);
                this.playerEntities.add(this.playerEntityId);
                yield converted;
            }
            case 0x02 -> this.hasNoHandshake() ? null : Alpha126LoginCodec.toAlpha(beta);
            case 0x03, 0xFF -> Alpha126LoginCodec.toAlpha(beta);
            case 0x00 -> copyFixed(beta, 1);
            case 0x04 -> this.wireProtocol == 13 || this.wireProtocol == 14 ? null : copyFixed(beta, 9);
            case 0x05 -> this.equipment(beta);
            case 0x06 -> this.alphaProtocol == 1 ? null : copyFixed(beta, 13);
            case 0x08 -> {
                requireLength(beta, 3);
                if (this.alphaProtocol < 5) {
                    yield beta.getShort(start + 1) <= 0 ? oldClientDisconnect() : null;
                }
                yield health(beta);
            }
            case 0x09 -> {
                requireLength(beta, 2);
                if (this.alphaProtocol < 5) {
                    // No respawn packet exists in this protocol. A fresh
                    // login is safer than leaving it in a stale dimension.
                    yield oldClientDisconnect();
                }
                this.dimension = beta.getByte(start + 1);
                this.inventory.clear();
                this.unsupportedWindowId = -1;
                this.windowGeneration++;
                this.visibleEntities.clear();
                this.playerEntities.clear();
                this.itemEntities.clear();
                this.objectEntities.clear();
                this.vehicleEntities.clear();
                if (this.playerEntityId != null) {
                    this.visibleEntities.add(this.playerEntityId);
                    this.playerEntities.add(this.playerEntityId);
                }
                yield Unpooled.buffer(1).writeByte(0x09);
            }
            case 0x0A -> copyFixed(beta, 2);
            case 0x0B -> copyFixed(beta, 34);
            case 0x0C -> copyFixed(beta, 10);
            case 0x0D -> copyFixed(beta, 42);
            case 0x12 -> this.visibleAnimation(beta);
            case 0x14 -> this.playerSpawn(beta);
            case 0x15 -> this.itemSpawn(beta);
            case 0x16 -> this.collectItem(beta);
            case 0x17 -> this.objectSpawn(beta);
            case 0x18 -> this.alphaProtocol == 1 ? this.suppressEarlyMob(beta) : this.mobSpawn(beta);
            case 0x1C -> this.alphaProtocol <= 3 ? null : this.visibleVelocity(beta);
            case 0x1D -> this.visibleEntityPacket(beta, 5, true);
            case 0x1E -> this.visibleEntityPacket(beta, 5, false);
            case 0x1F -> this.visibleEntityPacket(beta, 8, false);
            case 0x20 -> this.visibleEntityPacket(beta, 7, false);
            case 0x21 -> this.visibleEntityPacket(beta, 10, false);
            case 0x22 -> this.visibleEntityPacket(beta, 19, false);
            case 0x26 -> this.alphaProtocol < 5 ? null : this.visibleEntityPacket(beta, 6, false);
            case 0x27 -> this.alphaProtocol <= 3 ? null : this.attach(beta);
            case 0x28 -> this.alphaProtocol <= 4 ? null : this.entityMetadata(beta);
            case 0x32 -> copyFixed(beta, 10);
            case 0x33, 0x34, 0x35 -> Alpha126WorldCodec.toAlpha(beta, this.alphaProtocol);
            case 0x3C -> this.alphaProtocol <= 5 ? explosionAsBlockChanges(beta) : explosion(beta);
            case 0x64 -> {
                if (beta.readableBytes() < 2) {
                    throw new CorruptedFrameException("Incomplete Beta window open");
                }
                // Alpha windows are not translated. Do not infer hotbar slots
                // while the server is tracking an invisible container.
                this.unsupportedWindowId = beta.getUnsignedByte(start + 1);
                this.windowGeneration++;
                this.inventory.invalidateSelection();
                yield null;
            }
            case 0x65 -> {
                requireLength(beta, 2);
                if (this.unsupportedWindowId == beta.getUnsignedByte(start + 1)) {
                    this.unsupportedWindowId = -1;
                    this.windowGeneration++;
                }
                this.inventory.invalidateSelection();
                yield null;
            }
            case 0x67, 0x68 -> {
                if (this.alphaProtocol == 1) {
                    // This client cannot receive a full inventory snapshot;
                    // keep selection disabled rather than inventing one.
                    this.inventory.invalidateSelection();
                    yield null;
                }
                final ByteBuf result = this.inventory.translate(beta);
                if (this.unsupportedWindowId >= 0) {
                    this.inventory.invalidateSelection();
                }
                yield result;
            }
            // Other windows, unsupported objects, signs and unknown Beta features are
            // suppressed until they have a verified Alpha translation.
            default -> null;
        };
    }

    boolean closesOldClient(final ByteBuf beta) {
        if (this.alphaProtocol >= 5 || !beta.isReadable()) {
            return false;
        }
        final int start = beta.readerIndex();
        return beta.getUnsignedByte(start) == 0x09
            || beta.getUnsignedByte(start) == 0x08 && beta.readableBytes() == 3 && beta.getShort(start + 1) <= 0
            || this.alphaProtocol <= 2 && beta.getUnsignedByte(start) == 1 && beta.readableBytes() >= 2
                && beta.getByte(beta.writerIndex() - 1) != 0;
    }

    private static ByteBuf oldClientDisconnect() {
        final String reason = "This Alpha version cannot handle death or respawn or dimension changes; reconnect";
        final ByteBuf result = Unpooled.buffer(3 + reason.length()).writeByte(0xFF).writeShort(reason.length());
        for (int i = 0; i < reason.length(); i++) {
            result.writeByte(reason.charAt(i));
        }
        return result;
    }

    private ByteBuf selectItem(final ByteBuf alpha) {
        requireLength(alpha, 7);
        final int itemId = alpha.getShort(alpha.readerIndex() + 5);
        if (itemId < -1) {
            return null;
        }
        final int slot = this.inventory.uniqueHotbarSlot(itemId);
        return slot < 0 ? null : Unpooled.buffer(3).writeByte(0x10).writeShort(slot);
    }

    private ByteBuf useItem(final ByteBuf alpha) {
        requireLength(alpha, 13);
        final int start = alpha.readerIndex();
        final int itemId = alpha.getShort(start + 1);
        final int y = alpha.getUnsignedByte(start + 7);
        final int face = alpha.getUnsignedByte(start + 12);
        if (itemId < -1 || face != 255 && (face > 5 || y > 127)) {
            return null;
        }
        final int slot = this.inventory.uniqueHotbarSlot(itemId);
        if (slot < 0) {
            return null;
        }
        // Alpha reports only an item ID; reconstruct a Beta stack from the
        // server snapshot and select the proven unique hotbar slot first.
        final ByteBuf output = Unpooled.buffer(19);
        output.writeByte(0x10).writeShort(slot);
        output.writeByte(0x0F).writeBytes(alpha, start + 3, 10);
        this.inventory.writeHotbarItem(output, slot);
        return output;
    }

    private ByteBuf interact(final ByteBuf alpha) {
        requireLength(alpha, 10);
        final int start = alpha.readerIndex();
        final int target = alpha.getInt(start + 5);
        final int action = alpha.getUnsignedByte(start + 9);
        // Only entities previously sent to this client can be targeted. The
        // Beta and Alpha packets use the same entity IDs and click flag.
        if (action > 1 || !this.visibleEntities.contains(target) || this.itemEntities.contains(target)
                || this.objectEntities.contains(target) && !this.vehicleEntities.contains(target)
                || this.playerEntityId != null && target == this.playerEntityId) {
            return null;
        }
        return alpha.retainedDuplicate();
    }

    private static ByteBuf dig(final ByteBuf alpha) {
        requireLength(alpha, 12);
        final int start = alpha.readerIndex();
        final int status = alpha.getUnsignedByte(start + 1);
        final int y = alpha.getUnsignedByte(start + 6);
        final int face = alpha.getUnsignedByte(start + 11);
        // Alpha sends 0=start, 1=continue, 2=abort and 3=finish.
        // Beta2Release handles 0=start and 2=finish; its own timeout handles
        // aborts. Forwarding Alpha's 2 verbatim would finish an aborted dig.
        if ((status != 0 && status != 3) || y > 127 || face > 5) {
            return null;
        }
        if (status == 0) {
            return alpha.retainedDuplicate();
        }
        final ByteBuf result = alpha.copy();
        result.setByte(result.readerIndex() + 1, 2);
        return result;
    }

    private ByteBuf animation(final ByteBuf alpha) {
        requireLength(alpha, 6);
        final int start = alpha.readerIndex();
        final int type = alpha.getUnsignedByte(start + 5);
        if (type == 1) {
            // The common animation 1 is a hand swing in both protocols.
            return alpha.retainedDuplicate();
        }
        // Alpha sends start/stop sneaking as animation 104/105. Beta sends
        // entity action 1/2 instead. Never let a client act as another entity.
        if ((type == 104 || type == 105) && this.isLocalPlayer(alpha.getInt(start + 1))) {
            return Unpooled.buffer(6).writeByte(0x13).writeInt(this.playerEntityId).writeByte(type == 104 ? 1 : 2);
        }
        return null;
    }

    private static ByteBuf health(final ByteBuf beta) {
        requireLength(beta, 3);
        final int health = beta.getShort(beta.readerIndex() + 1);
        return Unpooled.buffer(2).writeByte(0x08).writeByte(Math.max(0, Math.min(20, health)));
    }

    private ByteBuf equipment(final ByteBuf beta) {
        requireLength(beta, 11);
        final int start = beta.readerIndex();
        final int entityId = beta.getInt(start + 1);
        final int slot = beta.getShort(start + 5);
        if (slot != 0 || !this.playerEntities.contains(entityId)) {
            return null;
        }
        return Unpooled.buffer(7).writeByte(0x10).writeInt(entityId)
            .writeShort(this.heldItem(beta.getShort(start + 7)));
    }

    private int heldItem(final int itemId) {
        return Alpha126InventoryView.isAlphaItemFor(itemId, this.alphaProtocol) ? itemId : 0;
    }

    private ByteBuf playerSpawn(final ByteBuf beta) {
        final ByteBuf input = beta.duplicate();
        final ByteBuf result = Unpooled.buffer();
        try {
            input.readByte();
            final int entityId = input.readInt();
            final int length = input.readShort();
            if (length < 0 || length > 16 || input.readableBytes() != length * 2 + 16) {
                throw new CorruptedFrameException("Invalid Beta player spawn name");
            }
            if (this.isLocalPlayer(entityId)) {
                result.release();
                return null;
            }
            final StringBuilder name = new StringBuilder(length);
            for (int i = 0; i < length; i++) {
                name.append(input.readChar());
            }
            result.writeByte(0x14).writeInt(entityId);
            try (DataOutputStream stream = new DataOutputStream(new ByteBufOutputStream(result))) {
                stream.writeUTF(name.toString());
            }
            result.writeBytes(input, 14); // position and rotation
            result.writeShort(this.heldItem(input.readShort()));
            this.itemEntities.remove(entityId);
            this.objectEntities.remove(entityId);
            this.vehicleEntities.remove(entityId);
            this.visibleEntities.add(entityId);
            this.playerEntities.add(entityId);
            return result;
        } catch (final IOException | IndexOutOfBoundsException e) {
            result.release();
            throw new CorruptedFrameException("Invalid Beta player spawn", e);
        } catch (final RuntimeException e) {
            result.release();
            throw e;
        }
    }

    private ByteBuf itemSpawn(final ByteBuf beta) {
        requireLength(beta, 25);
        final int start = beta.readerIndex();
        final int entityId = beta.getInt(start + 1);
        final int itemId = beta.getShort(start + 5);
        final int count = beta.getUnsignedByte(start + 7);
        if (this.isLocalPlayer(entityId)) {
            return null;
        }
        if (!Alpha126InventoryView.isAlphaItemFor(itemId, this.alphaProtocol) || count == 0 || count > 64) {
            return this.suppressSpawn(entityId);
        }
        // Beta adds a two-byte item damage field between count and position.
        final ByteBuf result = Unpooled.buffer(23);
        result.writeBytes(beta, start, 8);
        result.writeBytes(beta, start + 10, 15);
        this.visibleEntities.add(entityId);
        this.playerEntities.remove(entityId);
        this.objectEntities.remove(entityId);
        this.vehicleEntities.remove(entityId);
        this.itemEntities.add(entityId);
        return result;
    }

    private ByteBuf collectItem(final ByteBuf beta) {
        requireLength(beta, 9);
        final int start = beta.readerIndex();
        final int itemId = beta.getInt(start + 1);
        final int collectorId = beta.getInt(start + 5);
        if (!this.itemEntities.remove(itemId)) {
            return null;
        }
        this.visibleEntities.remove(itemId);
        if (!this.visibleEntities.contains(collectorId) || this.itemEntities.contains(collectorId)
                || this.objectEntities.contains(collectorId)) {
            // Remove the visible item even if Alpha never saw the collector.
            return Unpooled.buffer(5).writeByte(0x1D).writeInt(itemId);
        }
        return beta.retainedDuplicate();
    }

    private ByteBuf objectSpawn(final ByteBuf beta) {
        final int start = beta.readerIndex();
        if (beta.readableBytes() < 22) {
            throw new CorruptedFrameException("Incomplete Beta object spawn");
        }
        final int thrower = beta.getInt(start + 18);
        requireLength(beta, thrower > 0 ? 28 : 22);
        final int type = beta.getUnsignedByte(start + 5);
        final int entityId = beta.getInt(start + 1);
        if (this.isLocalPlayer(entityId)) {
            return null;
        }
        // Alpha only constructs these specific entities. An unknown type is
        // ignored rather than tracked as an entity that does not exist there.
        if (type != 1 && type != 10 && type != 11 && type != 12
                && type != 50 && type != 60 && type != 61 && type != 90
                || this.alphaProtocol <= 4 && (type == 50 || type == 60 || type == 61)
                || this.alphaProtocol <= 3 && type == 90) {
            return this.suppressSpawn(entityId);
        }
        final ByteBuf result = Unpooled.buffer(thrower > 0 && this.alphaProtocol > 3 ? 29 : 18);
        result.writeBytes(beta, start, 18); // Alpha omits Beta's thrower and velocity fields.
        if (thrower > 0 && this.alphaProtocol > 3) {
            // Alpha supports velocity as a separate packet; protocol 4/5 uses
            // four times the units of protocol 6 and Beta.
            result.writeByte(0x1C).writeInt(entityId);
            for (int offset = 22; offset < 28; offset += 2) {
                result.writeShort(this.scaleVelocity(beta.getShort(start + offset)));
            }
        }
        this.visibleEntities.add(entityId);
        this.playerEntities.remove(entityId);
        this.itemEntities.remove(entityId);
        this.objectEntities.add(entityId);
        if (type == 1 || type == 10 || type == 11 || type == 12) {
            this.vehicleEntities.add(entityId);
        } else {
            this.vehicleEntities.remove(entityId);
        }
        return result;
    }

    private ByteBuf suppressEarlyMob(final ByteBuf beta) {
        if (beta.readableBytes() < 21) {
            throw new CorruptedFrameException("Incomplete Beta mob spawn");
        }
        // The earliest client's entity registry has not been independently
        // verified. Remove an older visible entity if the ID is reused.
        return this.suppressSpawn(beta.getInt(beta.readerIndex() + 1));
    }

    private ByteBuf mobSpawn(final ByteBuf beta) {
        if (beta.readableBytes() < 21) {
            throw new CorruptedFrameException("Incomplete Beta mob spawn");
        }
        final int start = beta.readerIndex();
        final int type = beta.getUnsignedByte(start + 5);
        final int entityId = beta.getInt(start + 1);
        if (this.isLocalPlayer(entityId)) {
            return null;
        }
        // Pre-Halloween clients do not have ghasts or zombie pigmen.
        if (this.alphaProtocol <= 2 && (type == 56 || type == 57)) {
            return this.suppressSpawn(entityId);
        }
        // Only mob IDs instantiated and rendered by the Alpha 1.2.6 client.
        if (!(type == 50 || type == 51 || type == 52 || type == 53 || type == 54 || type == 55
                || type == 56 || type == 57 || type == 90 || type == 91 || type == 92 || type == 93)) {
            return this.suppressSpawn(entityId);
        }
        // These earlier clients use 91 for chicken, later reassigned to
        // sheep. Do not expose sheep or cow IDs without a verified mapping.
        if (this.alphaProtocol <= 3 && (type == 91 || type == 92)) {
            return this.suppressSpawn(entityId);
        }
        final ByteBuf metadata = beta.duplicate().readerIndex(start + 20);
        final int flags = readBaseFlags(metadata);
        this.itemEntities.remove(entityId);
        this.playerEntities.remove(entityId);
        this.objectEntities.remove(entityId);
        this.vehicleEntities.remove(entityId);
        this.visibleEntities.add(entityId);
        // Alpha has no metadata field on mob spawn; emit an animation after
        // the spawn for the subset of base flags Alpha can display.
        final ByteBuf result = Unpooled.buffer(flags < 0 ? 20 : 26);
        result.writeBytes(beta, start, 20);
        if (this.alphaProtocol <= 3 && type == 93) {
            result.setByte(result.readerIndex() + 5, 91);
        }
        if (flags >= 0 && this.alphaProtocol > 4) {
            appendBaseFlags(result, entityId, flags, false);
        }
        return result;
    }

    private ByteBuf entityMetadata(final ByteBuf beta) {
        try {
            final ByteBuf input = beta.duplicate();
            input.readByte();
            final int entityId = input.readInt();
            final int flags = readBaseFlags(input);
            if (flags < 0 || !this.visibleEntities.contains(entityId)) {
                return null;
            }
            final boolean player = this.playerEntities.contains(entityId) && !this.isLocalPlayer(entityId);
            final ByteBuf output = Unpooled.buffer(player ? 12 : 6);
            appendBaseFlags(output, entityId, flags, player);
            return output;
        } catch (final IndexOutOfBoundsException e) {
            throw new CorruptedFrameException("Incomplete Beta entity metadata", e);
        }
    }

    /** Reads the entire Beta metadata list and returns its base flags, or -1 if absent. */
    private static int readBaseFlags(final ByteBuf input) {
        try {
            int flags = -1;
            while (true) {
                final int header = input.readUnsignedByte();
                if (header == 127) {
                    if (input.isReadable()) {
                        throw new CorruptedFrameException("Trailing Beta entity metadata");
                    }
                    return flags;
                }
                final int type = header >>> 5;
                final int index = header & 31;
                switch (type) {
                    case 0 -> {
                        final int value = input.readUnsignedByte();
                        if (index == 0) {
                            // Beta2Release can emit burning and sneaking as
                            // separate entries for the same base-flags index.
                            flags = (flags < 0 ? 0 : flags) | value;
                        }
                    }
                    case 1 -> input.skipBytes(2);
                    case 2, 3 -> input.skipBytes(4);
                    case 4 -> {
                        final int length = input.readShort();
                        if (length < 0) {
                            throw new CorruptedFrameException("Invalid Beta metadata string");
                        }
                        input.skipBytes(length * 2);
                    }
                    case 5 -> {
                        if (input.readShort() >= 0) {
                            input.skipBytes(3);
                        }
                    }
                    case 6 -> input.skipBytes(12);
                    default -> throw new CorruptedFrameException("Unknown Beta metadata type: " + type);
                }
            }
        } catch (final IndexOutOfBoundsException e) {
            throw new CorruptedFrameException("Incomplete Beta entity metadata", e);
        }
    }

    private static void appendBaseFlags(final ByteBuf output, final int entityId, final int flags, final boolean player) {
        // Alpha animations 102/103 control fire, 104/105 player sneaking.
        output.writeByte(0x12).writeInt(entityId).writeByte((flags & 1) != 0 ? 102 : 103);
        if (player) {
            output.writeByte(0x12).writeInt(entityId).writeByte((flags & 2) != 0 ? 104 : 105);
        }
    }

    /** Remove a stale visible entity when an unsupported spawn reuses its ID. */
    private ByteBuf suppressSpawn(final int entityId) {
        // A malformed spawn must never remove the client's own player.
        if (this.isLocalPlayer(entityId) || !this.visibleEntities.remove(entityId)) {
            return null;
        }
        this.playerEntities.remove(entityId);
        this.itemEntities.remove(entityId);
        this.objectEntities.remove(entityId);
        this.vehicleEntities.remove(entityId);
        return Unpooled.buffer(5).writeByte(0x1D).writeInt(entityId);
    }

    private boolean isLocalPlayer(final int entityId) {
        return this.playerEntityId != null && this.playerEntityId == entityId;
    }

    private ByteBuf visibleAnimation(final ByteBuf beta) {
        requireLength(beta, 6);
        final int type = beta.getUnsignedByte(beta.readerIndex() + 5);
        if (this.alphaProtocol <= 4 && type != 1 || type != 1 && type != 2
                || type == 1 && !this.playerEntities.contains(beta.getInt(beta.readerIndex() + 1))) {
            return null;
        }
        return this.visibleEntityPacket(beta, 6, false);
    }

    private ByteBuf visibleVelocity(final ByteBuf beta) {
        requireLength(beta, 11);
        final int start = beta.readerIndex();
        if (!this.visibleEntities.contains(beta.getInt(start + 1))) {
            return null;
        }
        if (this.alphaProtocol > 5) {
            return beta.retainedDuplicate();
        }
        final ByteBuf result = Unpooled.buffer(11).writeByte(0x1C).writeInt(beta.getInt(start + 1));
        for (int offset = 5; offset < 11; offset += 2) {
            result.writeShort(this.scaleVelocity(beta.getShort(start + offset)));
        }
        return result;
    }

    private int scaleVelocity(final short value) {
        if (this.alphaProtocol > 5) {
            return value;
        }
        return Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, value * 4));
    }

    private ByteBuf visibleEntityPacket(final ByteBuf beta, final int length, final boolean remove) {
        requireLength(beta, length);
        final int entityId = beta.getInt(beta.readerIndex() + 1);
        if (!this.visibleEntities.contains(entityId) || remove && this.isLocalPlayer(entityId)) {
            return null;
        }
        if (remove) {
            this.visibleEntities.remove(entityId);
            this.playerEntities.remove(entityId);
            this.itemEntities.remove(entityId);
            this.objectEntities.remove(entityId);
            this.vehicleEntities.remove(entityId);
        }
        return beta.retainedDuplicate();
    }

    private ByteBuf attach(final ByteBuf beta) {
        requireLength(beta, 9);
        final int start = beta.readerIndex();
        final int entityId = beta.getInt(start + 1);
        final int vehicleId = beta.getInt(start + 5);
        if (!this.visibleEntities.contains(entityId) || vehicleId >= 0 && !this.visibleEntities.contains(vehicleId)) {
            return null;
        }
        return beta.retainedDuplicate();
    }

    /** Protocol 5 has no explosion packet; preserve its visible block removals. */
    private static ByteBuf explosionAsBlockChanges(final ByteBuf beta) {
        final ByteBuf filtered = explosion(beta);
        if (filtered == null) {
            return null;
        }
        try {
            final int start = filtered.readerIndex();
            final int count = filtered.getInt(start + 29);
            if (count == 0) {
                return null;
            }
            // Bound amplification from three-byte records to twelve-byte packets.
            if (count > 65535) {
                throw new TooLongFrameException("Too many early Alpha explosion block updates");
            }
            final int x = (int) filtered.getDouble(start + 1);
            final int y = (int) filtered.getDouble(start + 9);
            final int z = (int) filtered.getDouble(start + 17);
            final ByteBuf changes = Unpooled.buffer(count * 12);
            for (int index = 0; index < count; index++) {
                final int offset = start + 33 + index * 3;
                final long blockX = (long) x + filtered.getByte(offset);
                final int blockY = y + filtered.getByte(offset + 1);
                final long blockZ = (long) z + filtered.getByte(offset + 2);
                if (blockX >= Integer.MIN_VALUE && blockX <= Integer.MAX_VALUE
                        && blockZ >= Integer.MIN_VALUE && blockZ <= Integer.MAX_VALUE) {
                    changes.writeByte(0x35).writeInt((int) blockX).writeByte(blockY).writeInt((int) blockZ).writeShort(0);
                }
            }
            if (!changes.isReadable()) {
                changes.release();
                return null;
            }
            return changes;
        } finally {
            filtered.release();
        }
    }

    private static ByteBuf explosion(final ByteBuf beta) {
        if (beta.readableBytes() < 33) {
            throw new CorruptedFrameException("Incomplete Beta explosion");
        }
        final int count = beta.getInt(beta.readerIndex() + 29);
        if (count < 0 || 33L + count * 3L != beta.readableBytes()) {
            throw new CorruptedFrameException("Invalid Beta explosion length");
        }
        final int start = beta.readerIndex();
        final double x = beta.getDouble(start + 1);
        final double y = beta.getDouble(start + 9);
        final double z = beta.getDouble(start + 17);
        final float radius = beta.getFloat(start + 25);
        // Alpha's particle code divides by the radius. Do not send it
        // non-finite coordinates or a nonpositive/non-finite radius.
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(radius) || radius <= 0) {
            return null;
        }
        // Alpha casts the center to int (toward zero), then adds each signed
        // byte offset. Filter using that exact interpretation, not floor(y).
        final int centerY = (int) y;
        final ByteBuf result = Unpooled.buffer(33 + count * 3);
        result.writeBytes(beta, start, 29);
        final int countOffset = result.writerIndex();
        result.writeInt(0);
        int kept = 0;
        for (int i = 0; i < count; i++) {
            final int offset = start + 33 + i * 3;
            final long blockY = (long) centerY + beta.getByte(offset + 1);
            if (blockY >= 0 && blockY < 128) {
                result.writeBytes(beta, offset, 3);
                kept++;
            }
        }
        result.setInt(countOffset, kept);
        return result;
    }

    private static ByteBuf copyFixed(final ByteBuf packet, final int length) {
        requireLength(packet, length);
        return packet.retainedDuplicate();
    }

    private static void requireLength(final ByteBuf packet, final int length) {
        if (packet.readableBytes() != length) {
            throw new CorruptedFrameException("Invalid packet length: " + packet.readableBytes() + ", expected " + length);
        }
    }

    static final class UnsupportedAlphaVersionException extends CorruptedFrameException {

        private static final long serialVersionUID = 1L;

    }

}
