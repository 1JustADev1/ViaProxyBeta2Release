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
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;

public final class Alpha126InventoryViewTest {

    private Alpha126InventoryViewTest() {
    }

    public static void main(final String[] args) {
        final Alpha126InventoryView view = new Alpha126InventoryView();
        final ByteBuf beforeSnapshot = Unpooled.buffer().writeByte(0x67).writeByte(0).writeShort(36).writeShort(2).writeByte(1).writeShort(0);
        if (view.translate(beforeSnapshot) != null) {
            throw new AssertionError("Partial update before a snapshot invented an inventory group");
        }
        beforeSnapshot.release();
        final ByteBuf beta = Unpooled.buffer().writeByte(0x68).writeByte(0).writeShort(45);
        for (int i = 0; i < 45; i++) {
            switch (i) {
                case 1 -> beta.writeShort(35).writeByte(2).writeShort(14); // Alpha only has white wool
                case 5 -> beta.writeShort(310).writeByte(1).writeShort(7);
                case 8 -> beta.writeShort(313).writeByte(1).writeShort(5);
                case 9 -> beta.writeShort(256).writeByte(1).writeShort(3);
                case 36 -> beta.writeShort(1).writeByte(64).writeShort(0);
                case 44 -> beta.writeShort(351).writeByte(8).writeShort(0); // no Alpha equivalent
                default -> beta.writeShort(-1);
            }
        }
        final ByteBuf alpha = view.translate(beta);
        if (beta.readerIndex() != 0) {
            throw new AssertionError("Inventory decoder consumed the input");
        }
        final EmbeddedChannel framer = new EmbeddedChannel(new Alpha126PacketDecoder(Alpha126PacketDecoder.Direction.CLIENTBOUND));
        framer.writeInbound(alpha);
        final ByteBuf main = framer.readInbound();
        checkHeader(main, -1, 37);
        checkItem(main, 1, 64, 0);
        for (int i = 1; i < 9; i++) {
            checkEmpty(main);
        }
        checkItem(main, 256, 1, 3);
        for (int i = 10; i < 37; i++) {
            checkEmpty(main);
        }
        finish(main);
        final ByteBuf crafting = framer.readInbound();
        checkHeader(crafting, -2, 4);
        checkItem(crafting, 35, 2, 0);
        for (int i = 1; i < 4; i++) {
            checkEmpty(crafting);
        }
        finish(crafting);
        final ByteBuf armor = framer.readInbound();
        checkHeader(armor, -3, 4);
        checkItem(armor, 313, 1, 5);
        checkEmpty(armor);
        checkEmpty(armor);
        checkItem(armor, 310, 1, 7);
        finish(armor);
        if (framer.readInbound() != null) {
            throw new AssertionError("Extra inventory packet");
        }
        beta.release();
        framer.finishAndReleaseAll();

        // Updates refresh just the affected Alpha group without losing other slots.
        final ByteBuf slot = Unpooled.buffer().writeByte(0x67).writeByte(0).writeShort(36).writeShort(2).writeByte(4).writeShort(0);
        final ByteBuf changed = view.translate(slot);
        checkHeader(changed, -1, 37);
        checkItem(changed, 2, 4, 0);
        for (int i = 1; i < 9; i++) {
            checkEmpty(changed);
        }
        checkItem(changed, 256, 1, 3);
        changed.release();
        slot.release();

        final ByteBuf invalid = Unpooled.buffer().writeByte(0x68).writeByte(0).writeShort(45).writeShort(2);
        try {
            final ByteBuf result = view.translate(invalid);
            if (result != null) {
                result.release();
            }
            throw new AssertionError("Invalid inventory was accepted");
        } catch (final CorruptedFrameException expected) {
            // Expected; parsing must be atomic.
        } finally {
            invalid.release();
        }
        final ByteBuf check = Unpooled.buffer().writeByte(0x67).writeByte(0).writeShort(37).writeShort(-1);
        if (view.translate(check) != null) {
            throw new AssertionError("Partial update after a malformed snapshot replayed stale slots");
        }
        check.release();
        final ByteBuf other = Unpooled.buffer().writeByte(0x67).writeByte(1).writeShort(0).writeShort(-1);
        if (view.translate(other) != null) {
            throw new AssertionError("Non-player window was sent to Alpha");
        }
        other.release();
        preHalloweenInventory();
        selection();
        reconcileGroups();
        System.out.println("Alpha 1.2.6 inventory view tests passed");
    }

    private static void preHalloweenInventory() {
        final Alpha126InventoryView view = new Alpha126InventoryView();
        view.setProtocol(2);
        final ByteBuf input = Unpooled.buffer().writeByte(0x68).writeByte(0).writeShort(45);
        for (int slot = 0; slot < 45; slot++) {
            if (slot == 36) {
                input.writeShort(1).writeByte(3).writeShort(0);
            } else if (slot == 37) {
                input.writeShort(350).writeByte(1).writeShort(0);
            } else {
                input.writeShort(-1);
            }
        }
        final ByteBuf output = view.translate(input);
        final EmbeddedChannel framer = new EmbeddedChannel(new Alpha126PacketDecoder(Alpha126PacketDecoder.Direction.CLIENTBOUND));
        framer.writeInbound(output);
        final ByteBuf main = framer.readInbound();
        checkHeader(main, -1, 37);
        checkItem(main, 1, 3, 0);
        checkEmpty(main);
        main.release();
        if (view.uniqueHotbarSlot(1) != -1) {
            throw new AssertionError("Hidden later item did not invalidate hotbar inference");
        }
        framer.finishAndReleaseAll();
        input.release();
    }

    private static void selection() {
        final Alpha126InventoryView view = new Alpha126InventoryView();
        if (view.uniqueHotbarSlot(1) != -1) {
            throw new AssertionError("Unknown inventory was treated as complete");
        }
        final int[] hotbar = {1, 2, 3, 4, 5, 6, 7, 8, -1};
        update(view, hotbar);
        if (view.uniqueHotbarSlot(1) != 0 || view.uniqueHotbarSlot(8) != 7
                || view.uniqueHotbarSlot(0) != 8 || view.uniqueHotbarSlot(256) != -1) {
            throw new AssertionError("Unique hotbar items were not resolved");
        }
        final ByteBuf unchanged = alphaMain(hotbar, 1);
        if (view.reconcileClientInventory(unchanged) != null || unchanged.readerIndex() != 0 || view.uniqueHotbarSlot(1) != 0) {
            throw new AssertionError("Unchanged client inventory invalidated selection");
        }
        unchanged.release();
        // Some existing Alpha inventory snapshots contain 36 entries. Accept
        // them, but always project the normal 37-slot client shape.
        final ByteBuf legacy = alphaMain(hotbar, 1);
        legacy.setShort(5, 36).writerIndex(legacy.writerIndex() - 2);
        if (view.reconcileClientInventory(legacy) != null || view.uniqueHotbarSlot(1) != 0) {
            throw new AssertionError("Unchanged 36-slot report invalidated selection");
        }
        legacy.release();
        final ByteBuf extraSlot = alphaMain(hotbar, 1);
        extraSlot.writerIndex(extraSlot.writerIndex() - 2);
        extraSlot.writeShort(2).writeByte(1).writeShort(0);
        final ByteBuf extraCorrection = view.reconcileClientInventory(extraSlot);
        checkHeader(extraCorrection, -1, 37);
        extraCorrection.release();
        extraSlot.release();
        if (view.uniqueHotbarSlot(1) != -1) {
            throw new AssertionError("Unmapped Alpha slot retained trusted selection");
        }
        update(view, hotbar);
        final ByteBuf changed = alphaMain(hotbar, 2);
        final ByteBuf correction = view.reconcileClientInventory(changed);
        checkHeader(correction, -1, 37);
        for (int i = 0; i < 8; i++) {
            checkItem(correction, hotbar[i], 1, 0);
        }
        for (int i = 8; i < 37; i++) {
            checkEmpty(correction);
        }
        finish(correction);
        changed.release();
        if (view.uniqueHotbarSlot(1) != -1) {
            throw new AssertionError("Changed client inventory retained trusted selection");
        }
        update(view, hotbar);
        hotbar[1] = 1;
        update(view, hotbar);
        if (view.uniqueHotbarSlot(1) != -1) {
            throw new AssertionError("Duplicate hotbar ID was treated as unique");
        }
        hotbar[1] = 351; // Hidden unsupported items must not be treated as empty.
        update(view, hotbar);
        if (view.uniqueHotbarSlot(0) != -1 || view.uniqueHotbarSlot(1) != -1) {
            throw new AssertionError("Unsupported hotbar item did not invalidate inference");
        }
        hotbar[1] = 2;
        update(view, hotbar);
        view.invalidateSelection();
        final ByteBuf partial = Unpooled.buffer().writeByte(0x67).writeByte(0).writeShort(36).writeShort(1).writeByte(2).writeShort(0);
        final ByteBuf partialResult = view.translate(partial);
        partial.release();
        if (partialResult != null) {
            partialResult.release();
            throw new AssertionError("Partial update after invalidation replayed stale slots");
        }
        if (view.uniqueHotbarSlot(1) != -1) {
            throw new AssertionError("Partial update restored an invalidated inventory");
        }
        update(view, hotbar);
        if (view.uniqueHotbarSlot(1) != 0) {
            throw new AssertionError("Full inventory did not restore inference");
        }
        view.clear();
        if (view.uniqueHotbarSlot(1) != -1) {
            throw new AssertionError("Cleared inventory allowed inference");
        }
    }

    private static void reconcileGroups() {
        for (int target = 0; target < 3; target++) {
            final Alpha126InventoryView view = new Alpha126InventoryView();
            final ByteBuf beta = Unpooled.buffer().writeByte(0x68).writeByte(0).writeShort(45);
            for (int i = 0; i < 45; i++) {
                switch (i) {
                    case 1 -> beta.writeShort(35).writeByte(2).writeShort(14);
                    case 5 -> beta.writeShort(310).writeByte(1).writeShort(7);
                    case 8 -> beta.writeShort(313).writeByte(1).writeShort(5);
                    case 36 -> beta.writeShort(1).writeByte(10).writeShort(0);
                    case 44 -> beta.writeShort(351).writeByte(8).writeShort(0); // hidden
                    default -> beta.writeShort(-1);
                }
            }
            final ByteBuf projected = view.translate(beta);
            beta.release();
            final EmbeddedChannel framer = new EmbeddedChannel(new Alpha126PacketDecoder(Alpha126PacketDecoder.Direction.CLIENTBOUND));
            framer.writeInbound(projected);
            ByteBuf group = null;
            for (int i = 0; i < 3; i++) {
                final ByteBuf frame = framer.readInbound();
                if (i == target) {
                    group = frame;
                } else {
                    frame.release();
                }
            }
            framer.finishAndReleaseAll();
            if (group == null || view.reconcileClientInventory(group) != null || group.readerIndex() != 0) {
                throw new AssertionError("Unchanged inventory group was not accepted");
            }
            final ByteBuf modified = group.copy();
            // Change count in main/armor, or Alpha wool metadata in crafting.
            if (target == 1) {
                modified.setShort(10, 14);
            } else {
                modified.setByte(9, 3);
            }
            final ByteBuf correction = view.reconcileClientInventory(modified);
            if (correction == null || !ByteBufUtil.equals(group, correction)) {
                throw new AssertionError("Incorrect correction for inventory group " + target);
            }
            final ByteBuf repeatedCorrection = view.reconcileClientInventory(modified);
            if (repeatedCorrection == null || !ByteBufUtil.equals(group, repeatedCorrection) || view.uniqueHotbarSlot(1) != -1) {
                throw new AssertionError("Client edit was not corrected without trusting the selection");
            }
            repeatedCorrection.release();
            correction.release();
            modified.release();
            group.release();
        }
    }

    private static ByteBuf alphaMain(final int[] hotbar, final int firstCount) {
        final ByteBuf packet = Unpooled.buffer().writeByte(0x05).writeInt(-1).writeShort(37);
        for (int slot = 0; slot < 37; slot++) {
            final int id = slot < 9 ? hotbar[slot] : -1;
            packet.writeShort(id);
            if (id >= 0) {
                packet.writeByte(slot == 0 ? firstCount : 1).writeShort(0);
            }
        }
        return packet;
    }

    private static void update(final Alpha126InventoryView view, final int[] hotbar) {
        final ByteBuf packet = Unpooled.buffer().writeByte(0x68).writeByte(0).writeShort(45);
        for (int slot = 0; slot < 45; slot++) {
            final int id = slot >= 36 ? hotbar[slot - 36] : -1;
            packet.writeShort(id);
            if (id >= 0) {
                packet.writeByte(1).writeShort(0);
            }
        }
        final ByteBuf result = view.translate(packet);
        result.release();
        packet.release();
    }

    private static void checkHeader(final ByteBuf data, final int type, final int count) {
        if (data == null || data.readUnsignedByte() != 0x05 || data.readInt() != type || data.readUnsignedShort() != count) {
            throw new AssertionError("Wrong Alpha inventory header");
        }
    }

    private static void checkItem(final ByteBuf data, final int id, final int count, final int metadata) {
        if (data.readShort() != id || data.readUnsignedByte() != count || data.readShort() != metadata) {
            throw new AssertionError("Wrong inventory item " + id);
        }
    }

    private static void checkEmpty(final ByteBuf data) {
        if (data.readShort() != -1) {
            throw new AssertionError("Expected empty inventory slot");
        }
    }

    private static void finish(final ByteBuf data) {
        if (data.isReadable()) {
            throw new AssertionError("Trailing Alpha inventory bytes");
        }
        data.release();
    }

}
