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
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.TooLongFrameException;

import java.util.List;
import java.util.Objects;

/**
 * Splits Alpha 1.2.6 byte streams into complete packets, including the packet ID.
 * This only frames packets; it does not translate them or enable Alpha connections.
 * A separate instance is required for each connection and each direction.
 */
public final class Alpha126PacketDecoder extends ByteToMessageDecoder {

    public enum Direction {
        SERVERBOUND,
        CLIENTBOUND
    }

    private static final int MAX_FRAME_LENGTH = 2 * 1024 * 1024;
    // Alpha's player inventories contain at most a few dozen slots.
    private static final int MAX_INVENTORY_SLOTS = 256;
    private final Direction direction;
    private int protocol = 6;
    private boolean handshakeSeen;
    private boolean loginSeen;

    public Alpha126PacketDecoder(final Direction direction) {
        this.direction = Objects.requireNonNull(direction, "direction");
    }

    @Override
    protected void decode(final ChannelHandlerContext ctx, final ByteBuf input, final List<Object> output) {
        if (!input.isReadable()) {
            return;
        }
        final int start = input.readerIndex();
        final int id = input.getUnsignedByte(start);
        final int length = this.frameLength(input, start, id);
        if (length >= 0 && input.readableBytes() >= length) {
            if (this.direction == Direction.SERVERBOUND) {
                if (id == 0x02) {
                    this.handshakeSeen = true;
                } else if (id == 0x01 && (this.handshakeSeen || input.getInt(start + 1) == 13) && !this.loginSeen) {
                    // The next packet can already be in this same TCP read.
                    // Latch the first login here, before framing that packet;
                    // a duplicate login must not change the active layout.
                    final int version = input.getInt(start + 1);
                    this.protocol = version == 13 || version == 14 ? 1 : version;
                    this.loginSeen = true;
                }
            }
            output.add(input.readRetainedSlice(length));
        }
    }

    private int frameLength(final ByteBuf input, final int start, final int id) {
        // Lengths include the packet ID byte.
        return switch (id) {
            case 0x00 -> 1;
            case 0x01 -> this.loginLength(input, start);
            case 0x02, 0x03, 0xFF -> utfLength(input, start, 1);
            case 0x05 -> inventoryLength(input, start);
            case 0x07 -> {
                if (this.direction == Direction.SERVERBOUND && this.protocol <= 3 && this.loginSeen) {
                    throw new CorruptedFrameException("This Alpha protocol has no interaction packet");
                }
                yield this.fixed(Direction.SERVERBOUND, id, this.protocol == 4 ? 9 : 10);
            }
            case 0x09 -> 1;
            case 0x0A -> 2;
            case 0x0B -> 34;
            case 0x0C -> 10;
            case 0x0D -> 42;
            case 0x0E -> this.fixed(Direction.SERVERBOUND, id, 12);
            case 0x0F -> this.fixed(Direction.SERVERBOUND, id, 13);
            case 0x10 -> 7;
            case 0x12 -> 6;
            case 0x15 -> 23;
            case 0x3B -> shortSizedLength(input, start, 11);
            default -> this.clientboundLength(input, start, id);
        };
    }

    private int clientboundLength(final ByteBuf input, final int start, final int id) {
        if (this.direction != Direction.CLIENTBOUND) {
            throw new CorruptedFrameException("Unknown Alpha 1.2.6 serverbound packet: " + id);
        }
        return switch (id) {
            case 0x04 -> 9;
            case 0x06 -> 13;
            case 0x08 -> 2;
            case 0x11 -> 6;
            case 0x14 -> trailingFixedAfterUtf(input, start, 5, 16);
            case 0x16 -> 9;
            case 0x17 -> 18;
            case 0x18 -> 20;
            case 0x1C -> 11;
            case 0x1D, 0x1E -> 5;
            case 0x1F -> 8;
            case 0x20 -> 7;
            case 0x21 -> 10;
            case 0x22 -> 19;
            case 0x26 -> 6;
            case 0x27 -> 9;
            case 0x32 -> 10;
            case 0x33 -> intSizedLength(input, start, 14, 1);
            case 0x34 -> blockChangesLength(input, start);
            case 0x35 -> 12;
            case 0x3C -> intSizedLength(input, start, 29, 3);
            default -> throw new CorruptedFrameException("Unknown Alpha 1.2.6 clientbound packet: " + id);
        };
    }

    private int fixed(final Direction allowed, final int id, final int length) {
        if (this.direction != allowed) {
            throw new CorruptedFrameException("Unexpected Alpha 1.2.6 packet " + id + " in " + this.direction);
        }
        return length;
    }

    private int loginLength(final ByteBuf input, final int start) {
        // Entity ID / protocol version, username (modified UTF-8), password,
        // world seed, dimension. The second string was removed in later Beta.
        final int first = utfLength(input, start, 5);
        if (first < 0) {
            return -1;
        }
        final int second = utfLength(input, start, first);
        if (second < 0) {
            return -1;
        }
        if (this.direction == Direction.SERVERBOUND && available(input, start, 5)) {
            final int protocol = input.getInt(start + 1);
            // Older Alpha login packets do not have the world seed/dimension.
            // Frame unsupported old versions too, so they can be rejected
            // promptly instead of waiting indefinitely for a nonexistent tail.
            if (protocol == 1 || protocol == 2 || protocol == 13 || protocol == 14) {
                return second;
            }
        }
        return checkedLength((long) second + 9);
    }

    private static int trailingFixedAfterUtf(final ByteBuf input, final int start, final int offset, final int tail) {
        final int end = utfLength(input, start, offset);
        return end < 0 ? -1 : checkedLength((long) end + tail);
    }

    private static int utfLength(final ByteBuf input, final int start, final int offset) {
        if (!available(input, start, offset + 2)) {
            return -1;
        }
        return checkedLength((long) offset + 2 + input.getUnsignedShort(start + offset));
    }

    private static int shortSizedLength(final ByteBuf input, final int start, final int offset) {
        return shortSizedLength(input, start, offset, 1);
    }

    private static int shortSizedLength(final ByteBuf input, final int start, final int offset, final int multiplier) {
        if (!available(input, start, offset + 2)) {
            return -1;
        }
        final int count = input.getUnsignedShort(start + offset);
        return checkedLength((long) offset + 2 + (long) count * multiplier);
    }

    private static int blockChangesLength(final ByteBuf input, final int start) {
        if (!available(input, start, 11)) {
            return -1;
        }
        // Alpha 1.2.6 reads this short as unsigned, just like Beta 1.7.3.
        final int count = input.getUnsignedShort(start + 9);
        return checkedLength(11L + (long) count * 4);
    }

    private static int intSizedLength(final ByteBuf input, final int start, final int offset, final int multiplier) {
        if (!available(input, start, offset + 4)) {
            return -1;
        }
        final int count = input.getInt(start + offset);
        if (count < 0) {
            throw new CorruptedFrameException("Negative Alpha packet length/count: " + count);
        }
        return checkedLength((long) offset + 4 + (long) count * multiplier);
    }

    private static int inventoryLength(final ByteBuf input, final int start) {
        if (!available(input, start, 7)) {
            return -1;
        }
        final int count = input.getShort(start + 5);
        if (count < 0 || count > MAX_INVENTORY_SLOTS) {
            throw new CorruptedFrameException("Invalid Alpha inventory slot count: " + count);
        }
        int offset = 7;
        for (int i = 0; i < count; i++) {
            if (!available(input, start, offset + 2)) {
                return -1;
            }
            final int item = input.getShort(start + offset);
            offset += item < 0 ? 2 : 5;
            if (!available(input, start, offset)) {
                return -1;
            }
        }
        return offset;
    }

    private static boolean available(final ByteBuf input, final int start, final int length) {
        return input.writerIndex() - start >= length;
    }

    private static int checkedLength(final long length) {
        if (length > MAX_FRAME_LENGTH) {
            throw new TooLongFrameException("Alpha packet exceeds " + MAX_FRAME_LENGTH + " bytes");
        }
        return (int) length;
    }

}
