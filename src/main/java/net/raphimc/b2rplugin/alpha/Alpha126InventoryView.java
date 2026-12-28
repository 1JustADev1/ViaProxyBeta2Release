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
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.CorruptedFrameException;

import java.util.Arrays;

/** Display-only projection of Beta player inventory packets onto Alpha. */
final class Alpha126InventoryView {

    private final Item[] slots = new Item[45];
    private int protocol = 6;
    private boolean serverSnapshotKnown;
    private boolean complete;

    void setProtocol(final int protocol) {
        this.protocol = protocol;
        this.clear();
    }

    void clear() {
        Arrays.fill(this.slots, null);
        this.invalidateSelection();
    }

    /** The server view can no longer safely resolve a selected hotbar slot. */
    void invalidateSelection() {
        this.complete = false;
        this.serverSnapshotKnown = false;
    }

    /**
     * Alpha reports an item ID rather than a hotbar slot. Return a slot only
     * when the complete server snapshot makes that ID unambiguous. Hidden
     * items count as unknown, not as empty slots.
     */
    int uniqueHotbarSlot(final int itemId) {
        if (!this.complete) {
            return -1;
        }
        final int wanted = itemId <= 0 ? -1 : itemId;
        int match = -1;
        for (int slot = 0; slot < 9; slot++) {
            final Item item = this.slots[36 + slot];
            if (item != null && !item.displayable()) {
                return -1;
            }
            final int id = item == null ? -1 : item.id();
            if (id == wanted) {
                if (match != -1) {
                    return -1;
                }
                match = slot;
            }
        }
        return match;
    }

    /** Writes the last server-side item for a known slot in Beta wire format. */
    void writeHotbarItem(final ByteBuf output, final int slot) {
        final Item item = this.slots[36 + slot];
        if (item == null) {
            output.writeShort(-1);
        } else {
            output.writeShort(item.id()).writeByte(item.count()).writeShort(item.data());
        }
    }

    /**
     * Compare a client inventory report with the last trusted server view.
     * A conflicting edit is not forwarded: return a corrective Alpha packet
     * and disable hotbar inference until the next full server snapshot.
     */
    ByteBuf reconcileClientInventory(final ByteBuf packet) {
        if (!this.serverSnapshotKnown) {
            return null;
        }
        final ByteBuf input = packet.duplicate();
        try {
            if (input.readUnsignedByte() != 0x05) {
                throw new CorruptedFrameException("Not an Alpha inventory packet");
            }
            final int group = input.readInt();
            final int count = input.readShort();
            if ((group != -1 && group != -2 && group != -3)
                    || (count != groupSize(group) && !(group == -1 && count == 36))) {
                this.invalidateSelection();
                return null;
            }
            boolean matches = true;
            for (int i = 0; i < count; i++) {
                final Item expected = itemForGroup(this.slots, group, i);
                final int id = input.readShort();
                if (id < 0) {
                    if (id != -1 || expected != null && expected.displayable()) {
                        matches = false;
                    }
                } else {
                    final int amount = input.readUnsignedByte();
                    final int data = input.readShort();
                    if (expected == null || !expected.displayable() || id != expected.id()
                            || amount != expected.count() || data != expected.displayData()) {
                        matches = false;
                    }
                }
            }
            if (input.isReadable()) {
                throw new CorruptedFrameException("Trailing Alpha inventory bytes");
            }
            if (matches) {
                return null;
            }
            this.complete = false;
            final ByteBuf correction = Unpooled.buffer();
            writeGroup(correction, group, this.slots);
            return correction;
        } catch (final IndexOutOfBoundsException e) {
            this.invalidateSelection();
            throw new CorruptedFrameException("Incomplete Alpha inventory packet", e);
        } catch (final RuntimeException e) {
            this.invalidateSelection();
            throw e;
        }
    }

    /** Returns Alpha packet(s), or null for unsupported non-player windows. */
    ByteBuf translate(final ByteBuf packet) {
        final ByteBuf input = packet.duplicate();
        try {
            final int id = input.readUnsignedByte();
            if (id == 0x68) {
                return this.windowItems(input);
            } else if (id == 0x67) {
                return this.setSlot(input);
            }
            throw new CorruptedFrameException("Not a Beta inventory packet");
        } catch (final IndexOutOfBoundsException e) {
            this.invalidateSelection();
            throw new CorruptedFrameException("Incomplete Beta inventory packet", e);
        } catch (final RuntimeException e) {
            this.invalidateSelection();
            throw e;
        }
    }

    private ByteBuf windowItems(final ByteBuf input) {
        final int window = input.readByte();
        if (window != 0) {
            this.invalidateSelection();
            return null; // Other windows are deliberately unsupported.
        }
        final int count = input.readShort();
        if (count != this.slots.length) {
            this.invalidateSelection();
            return null;
        }
        // Parse first; a malformed packet must not partially update the view.
        final Item[] updated = new Item[count];
        for (int i = 0; i < count; i++) {
            updated[i] = this.readItem(input);
        }
        if (input.isReadable()) {
            throw new CorruptedFrameException("Trailing Beta inventory bytes");
        }
        System.arraycopy(updated, 0, this.slots, 0, count);
        this.serverSnapshotKnown = true;
        this.complete = true;
        final ByteBuf output = Unpooled.buffer();
        writeGroup(output, -1, this.slots);
        writeGroup(output, -2, this.slots);
        writeGroup(output, -3, this.slots);
        return output;
    }

    private ByteBuf setSlot(final ByteBuf input) {
        final int window = input.readByte();
        final int slot = input.readShort();
        if (window != 0) {
            this.invalidateSelection();
            return null;
        }
        if (slot < 1 || slot >= this.slots.length) {
            return null;
        }
        final Item item = this.readItem(input);
        if (input.isReadable()) {
            throw new CorruptedFrameException("Trailing Beta slot bytes");
        }
        this.slots[slot] = item;
        // Alpha has no single-slot update: emitting a whole group before a
        // trustworthy full snapshot would invent or replay the other slots.
        if (!this.serverSnapshotKnown) {
            return null;
        }
        final int group = slot <= 4 ? -2 : slot <= 8 ? -3 : -1;
        final ByteBuf output = Unpooled.buffer();
        writeGroup(output, group, this.slots);
        return output;
    }

    private Item readItem(final ByteBuf input) {
        final int id = input.readShort();
        if (id < 0) {
            // -1 is the only normal empty marker; treat other values as unknown.
            return id == -1 ? null : new Item(id, 0, 0, 0, false);
        }
        final int count = input.readUnsignedByte();
        final int data = input.readShort();
        final boolean displayable = count >= 1 && count <= 64 && isAlphaItemFor(id, this.protocol);
        final int displayData = displayable && id < 256 ? Alpha126BlockMapping.map(id, data & 15) & 15 : data;
        return new Item(id, count, data, displayData, displayable);
    }

    static boolean isAlphaItem(final int id) {
        return id >= 1 && id <= 20 || id == 35 || id >= 37 && id <= 91
            || id >= 256 && id <= 350 || id == 2256 || id == 2257;
    }

    static boolean isAlphaItemFor(final int id, final int protocol) {
        if (protocol <= 2) {
            // Conservative pre-Halloween subset; hide later items rather than
            // letting the old client render an unknown item or block ID.
            return id >= 1 && id <= 20 || id == 35 || id >= 37 && id <= (protocol == 1 ? 84 : 85)
                || id >= 256 && id <= 344 || id == 2256 || id == 2257;
        }
        return isAlphaItem(id);
    }

    private static int groupSize(final int group) {
        return group == -1 ? 37 : 4;
    }

    private static Item itemForGroup(final Item[] slots, final int group, final int index) {
        // Alpha's main array has an extra slot with no Beta player-inventory
        // counterpart. Keep it empty instead of aliasing the first hotbar slot.
        return group == -1 && index == 36 ? null : slots[betaSlot(group, index)];
    }

    private static int betaSlot(final int group, final int index) {
        if (group == -1) {
            return index < 9 ? 36 + index : index;
        } else if (group == -2) {
            return 1 + index;
        } else {
            return 8 - index;
        }
    }

    private static void writeGroup(final ByteBuf output, final int group, final Item[] slots) {
        final int count = groupSize(group);
        output.writeByte(0x05).writeInt(group).writeShort(count);
        for (int i = 0; i < count; i++) {
            final Item item = itemForGroup(slots, group, i);
            if (item == null || !item.displayable()) {
                output.writeShort(-1);
            } else {
                output.writeShort(item.id()).writeByte(item.count()).writeShort(item.displayData());
            }
        }
    }

    private record Item(int id, int count, int data, int displayData, boolean displayable) {
    }

}
