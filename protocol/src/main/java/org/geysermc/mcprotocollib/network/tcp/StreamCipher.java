package org.geysermc.mcprotocollib.network.tcp;

import com.velocitypowered.natives.encryption.VelocityCipher;
import com.velocitypowered.natives.util.BufferPreference;
import io.netty.buffer.ByteBuf;

import javax.crypto.Cipher;
import javax.crypto.ShortBufferException;

record StreamCipher(Cipher cipher) implements VelocityCipher {
    @Override
    public BufferPreference preferredBufferType() {
        return BufferPreference.HEAP_REQUIRED;
    }

    @Override
    public void process(ByteBuf buffer) {
        var offset = buffer.arrayOffset() + buffer.readerIndex();
        var length = buffer.readableBytes();
        try {
            if (cipher.update(buffer.array(), offset, length, buffer.array(), offset) != length) {
                throw new IllegalStateException("Stream cipher buffered packet data");
            }
        } catch (ShortBufferException e) {
            throw new IllegalStateException("Stream cipher expanded packet data", e);
        }
    }

    @Override
    public void close() { }
}
