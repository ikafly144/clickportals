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

import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.event.EventManager;
import com.github.retrooper.packetevents.injector.ChannelInjector;
import com.github.retrooper.packetevents.manager.player.PlayerManager;
import com.github.retrooper.packetevents.manager.protocol.ProtocolManager;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.netty.NettyManager;
import com.github.retrooper.packetevents.netty.buffer.ByteBufAllocationOperator;
import com.github.retrooper.packetevents.netty.buffer.ByteBufOperator;
import com.github.retrooper.packetevents.netty.channel.ChannelOperator;
import com.github.retrooper.packetevents.util.LogManager;
import java.nio.charset.Charset;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * Lightweight in-memory {@link NettyManager} and {@link ByteBufOperator} for unit and performance tests
 * without requiring Netty runtime classes on the test classpath.
 */
public final class TestPacketBuffers {

    private TestPacketBuffers() {}

    public static final class HeapByteBuf {
        private byte[] data;
        private int readerIndex;
        private int writerIndex;
        private int markedReaderIndex;
        private int markedWriterIndex;

        public HeapByteBuf(final int initialCapacity) {
            this.data = new byte[Math.max(16, initialCapacity)];
        }

        private void ensureWritable(final int minWritableBytes) {
            final int required = writerIndex + minWritableBytes;
            if (required > data.length) {
                int newCap = data.length;
                while (newCap < required) {
                    newCap <<= 1;
                }
                data = Arrays.copyOf(data, newCap);
            }
        }

        private void checkReadable(final int length) {
            if (length < 0 || readerIndex + length > writerIndex) {
                throw new IndexOutOfBoundsException(
                        "readerIndex=" + readerIndex + ", length=" + length + ", writerIndex=" + writerIndex);
            }
        }

        public int readerIndex() {
            return readerIndex;
        }

        public void readerIndex(final int index) {
            if (index < 0 || index > writerIndex) {
                throw new IndexOutOfBoundsException("readerIndex=" + index + ", writerIndex=" + writerIndex);
            }
            this.readerIndex = index;
        }

        public int writerIndex() {
            return writerIndex;
        }

        public void writerIndex(final int index) {
            if (index < readerIndex || index > data.length) {
                throw new IndexOutOfBoundsException("writerIndex=" + index);
            }
            this.writerIndex = index;
        }

        public int readableBytes() {
            return writerIndex - readerIndex;
        }

        public byte readByte() {
            checkReadable(1);
            return data[readerIndex++];
        }

        public short readShort() {
            checkReadable(2);
            final int hi = data[readerIndex++] & 0xFF;
            final int lo = data[readerIndex++] & 0xFF;
            return (short) ((hi << 8) | lo);
        }

        public int readMedium() {
            checkReadable(3);
            final int b0 = data[readerIndex++] & 0xFF;
            final int b1 = data[readerIndex++] & 0xFF;
            final int b2 = data[readerIndex++] & 0xFF;
            final int val = (b0 << 16) | (b1 << 8) | b2;
            return (val & 0x800000) != 0 ? (val | 0xFF000000) : val;
        }

        public int readInt() {
            checkReadable(4);
            final int b0 = data[readerIndex++] & 0xFF;
            final int b1 = data[readerIndex++] & 0xFF;
            final int b2 = data[readerIndex++] & 0xFF;
            final int b3 = data[readerIndex++] & 0xFF;
            return (b0 << 24) | (b1 << 16) | (b2 << 8) | b3;
        }

        public long readLong() {
            checkReadable(8);
            final long hi = Integer.toUnsignedLong(readInt());
            final long lo = Integer.toUnsignedLong(readInt());
            return (hi << 32) | lo;
        }

        public void writeByte(final int value) {
            ensureWritable(1);
            data[writerIndex++] = (byte) value;
        }

        public void writeShort(final int value) {
            ensureWritable(2);
            data[writerIndex++] = (byte) (value >>> 8);
            data[writerIndex++] = (byte) value;
        }

        public void writeShortLE(final int value) {
            ensureWritable(2);
            data[writerIndex++] = (byte) value;
            data[writerIndex++] = (byte) (value >>> 8);
        }

        public void writeMedium(final int value) {
            ensureWritable(3);
            data[writerIndex++] = (byte) (value >>> 16);
            data[writerIndex++] = (byte) (value >>> 8);
            data[writerIndex++] = (byte) value;
        }

        public void writeInt(final int value) {
            ensureWritable(4);
            data[writerIndex++] = (byte) (value >>> 24);
            data[writerIndex++] = (byte) (value >>> 16);
            data[writerIndex++] = (byte) (value >>> 8);
            data[writerIndex++] = (byte) value;
        }

        public void writeLong(final long value) {
            ensureWritable(8);
            writeInt((int) (value >>> 32));
            writeInt((int) value);
        }
    }

    public static HeapByteBuf buffer() {
        return new HeapByteBuf(64);
    }

    public static PacketEventsAPI<Object> createApi(
            final ServerManager serverManager,
            final EventManager eventManager,
            final @Nullable PlayerManager playerManager,
            final NettyManager nettyManager,
            final LogManager logManager
    ) {
        return new PacketEventsAPI<>() {
            @Override
            public EventManager getEventManager() {
                return eventManager;
            }

            @Override
            public LogManager getLogManager() {
                return logManager;
            }

            @Override
            public boolean isLoaded() {
                return true;
            }

            @Override
            public void init() {}

            @Override
            public boolean isInitialized() {
                return true;
            }

            @Override
            public boolean isTerminated() {
                return false;
            }

            @Override
            public Object getPlugin() {
                return this;
            }

            @Override
            public ServerManager getServerManager() {
                return serverManager;
            }

            @Override
            public ProtocolManager getProtocolManager() {
                throw new UnsupportedOperationException("ProtocolManager not used in unit tests");
            }

            @Override
            public PlayerManager getPlayerManager() {
                if (playerManager == null) {
                    throw new UnsupportedOperationException("PlayerManager not configured");
                }
                return playerManager;
            }

            @Override
            public NettyManager getNettyManager() {
                return nettyManager;
            }

            @Override
            public ChannelInjector getInjector() {
                throw new UnsupportedOperationException("ChannelInjector not used in unit tests");
            }
        };
    }

    public static NettyManager createNettyManager() {
        final ByteBufOperator operator = new HeapByteBufOperator();
        final ByteBufAllocationOperator allocator = new ByteBufAllocationOperator() {
            @Override
            public Object wrappedBuffer(final byte[] bytes) {
                final HeapByteBuf buf = new HeapByteBuf(bytes.length);
                operator.writeBytes(buf, bytes);
                return buf;
            }

            @Override
            public Object copiedBuffer(final byte[] bytes) {
                return wrappedBuffer(bytes);
            }

            @Override
            public Object buffer() {
                return new HeapByteBuf(64);
            }

            @Override
            public Object buffer(final int initialCapacity) {
                return new HeapByteBuf(initialCapacity);
            }

            @Override
            public Object directBuffer() {
                return new HeapByteBuf(64);
            }

            @Override
            public Object directBuffer(final int initialCapacity) {
                return new HeapByteBuf(initialCapacity);
            }

            @Override
            public Object compositeBuffer() {
                return new HeapByteBuf(64);
            }

            @Override
            public Object compositeBuffer(final int maxNumComponents) {
                return new HeapByteBuf(64);
            }

            @Override
            public Object emptyBuffer() {
                return new HeapByteBuf(0);
            }
        };
        return new NettyManager() {
            @Override
            public ChannelOperator getChannelOperator() {
                throw new UnsupportedOperationException("ChannelOperator not used in unit tests");
            }

            @Override
            public ByteBufOperator getByteBufOperator() {
                return operator;
            }

            @Override
            public ByteBufAllocationOperator getByteBufAllocationOperator() {
                return allocator;
            }
        };
    }

    private static final class HeapByteBufOperator implements ByteBufOperator {
        private static HeapByteBuf asBuf(final Object buffer) {
            return (HeapByteBuf) buffer;
        }

        @Override
        public int capacity(final Object buffer) {
            return asBuf(buffer).data.length;
        }

        @Override
        public Object capacity(final Object buffer, final int capacity) {
            final HeapByteBuf buf = asBuf(buffer);
            buf.data = Arrays.copyOf(buf.data, capacity);
            return buf;
        }

        @Override
        public int readerIndex(final Object buffer) {
            return asBuf(buffer).readerIndex();
        }

        @Override
        public Object readerIndex(final Object buffer, final int readerIndex) {
            final HeapByteBuf buf = asBuf(buffer);
            buf.readerIndex(readerIndex);
            return buf;
        }

        @Override
        public int writerIndex(final Object buffer) {
            return asBuf(buffer).writerIndex();
        }

        @Override
        public Object writerIndex(final Object buffer, final int writerIndex) {
            final HeapByteBuf buf = asBuf(buffer);
            buf.writerIndex(writerIndex);
            return buf;
        }

        @Override
        public int readableBytes(final Object buffer) {
            return asBuf(buffer).readableBytes();
        }

        @Override
        public int writableBytes(final Object buffer) {
            final HeapByteBuf buf = asBuf(buffer);
            return buf.data.length - buf.writerIndex;
        }

        @Override
        public Object clear(final Object buffer) {
            final HeapByteBuf buf = asBuf(buffer);
            buf.readerIndex = 0;
            buf.writerIndex = 0;
            return buf;
        }

        @Override
        public byte readByte(final Object buffer) {
            return asBuf(buffer).readByte();
        }

        @Override
        public short readShort(final Object buffer) {
            return asBuf(buffer).readShort();
        }

        @Override
        public int readMedium(final Object buffer) {
            return asBuf(buffer).readMedium();
        }

        @Override
        public int readInt(final Object buffer) {
            return asBuf(buffer).readInt();
        }

        @Override
        public long readUnsignedInt(final Object buffer) {
            return Integer.toUnsignedLong(asBuf(buffer).readInt());
        }

        @Override
        public long readLong(final Object buffer) {
            return asBuf(buffer).readLong();
        }

        @Override
        public void writeByte(final Object buffer, final int value) {
            asBuf(buffer).writeByte(value);
        }

        @Override
        public void writeShort(final Object buffer, final int value) {
            asBuf(buffer).writeShort(value);
        }

        @Override
        public void writeShortLE(final Object buffer, final int value) {
            asBuf(buffer).writeShortLE(value);
        }

        @Override
        public void writeMedium(final Object buffer, final int value) {
            asBuf(buffer).writeMedium(value);
        }

        @Override
        public void writeInt(final Object buffer, final int value) {
            asBuf(buffer).writeInt(value);
        }

        @Override
        public void writeLong(final Object buffer, final long value) {
            asBuf(buffer).writeLong(value);
        }

        @Override
        public Object getBytes(final Object buffer, final int index, final byte[] destination) {
            final HeapByteBuf buf = asBuf(buffer);
            System.arraycopy(buf.data, index, destination, 0, destination.length);
            return buf;
        }

        @Override
        public short getUnsignedByte(final Object buffer, final int index) {
            return (short) (asBuf(buffer).data[index] & 0xFF);
        }

        @Override
        public boolean isReadable(final Object buffer) {
            return asBuf(buffer).readableBytes() > 0;
        }

        @Override
        public Object copy(final Object buffer) {
            final HeapByteBuf src = asBuf(buffer);
            final int len = src.readableBytes();
            final HeapByteBuf copy = new HeapByteBuf(len);
            System.arraycopy(src.data, src.readerIndex, copy.data, 0, len);
            copy.writerIndex = len;
            return copy;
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
            return asBuf(buffer).data;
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
            final HeapByteBuf src = asBuf(buffer);
            src.checkReadable(length);
            final HeapByteBuf slice = new HeapByteBuf(length);
            System.arraycopy(src.data, src.readerIndex, slice.data, 0, length);
            src.readerIndex += length;
            slice.writerIndex = length;
            return slice;
        }

        @Override
        public Object readBytes(final Object buffer, final byte[] destination, final int destinationIndex, final int length) {
            final HeapByteBuf src = asBuf(buffer);
            src.checkReadable(length);
            System.arraycopy(src.data, src.readerIndex, destination, destinationIndex, length);
            src.readerIndex += length;
            return src;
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
        public Object writeBytes(final Object buffer, final Object srcObj) {
            final HeapByteBuf dst = asBuf(buffer);
            final HeapByteBuf src = asBuf(srcObj);
            final int len = src.readableBytes();
            dst.ensureWritable(len);
            System.arraycopy(src.data, src.readerIndex, dst.data, dst.writerIndex, len);
            src.readerIndex += len;
            dst.writerIndex += len;
            return dst;
        }

        @Override
        public Object writeBytes(final Object buffer, final byte[] bytes) {
            return writeBytes(buffer, bytes, 0, bytes.length);
        }

        @Override
        public Object writeBytes(final Object buffer, final byte[] bytes, final int offset, final int length) {
            final HeapByteBuf dst = asBuf(buffer);
            dst.ensureWritable(length);
            System.arraycopy(bytes, offset, dst.data, dst.writerIndex, length);
            dst.writerIndex += length;
            return dst;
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
            final HeapByteBuf buf = asBuf(buffer);
            buf.checkReadable(length);
            buf.readerIndex += length;
            return buf;
        }

        @Override
        public String toString(final Object buffer, final int index, final int length, final Charset charset) {
            return new String(asBuf(buffer).data, index, length, charset);
        }

        @Override
        public Object markReaderIndex(final Object buffer) {
            final HeapByteBuf buf = asBuf(buffer);
            buf.markedReaderIndex = buf.readerIndex;
            return buf;
        }

        @Override
        public Object resetReaderIndex(final Object buffer) {
            final HeapByteBuf buf = asBuf(buffer);
            buf.readerIndex = buf.markedReaderIndex;
            return buf;
        }

        @Override
        public Object markWriterIndex(final Object buffer) {
            final HeapByteBuf buf = asBuf(buffer);
            buf.markedWriterIndex = buf.writerIndex;
            return buf;
        }

        @Override
        public Object resetWriterIndex(final Object buffer) {
            final HeapByteBuf buf = asBuf(buffer);
            buf.writerIndex = buf.markedWriterIndex;
            return buf;
        }

        @Override
        public Object allocateNewBuffer(final Object buffer) {
            return new HeapByteBuf(64);
        }
    }
}
