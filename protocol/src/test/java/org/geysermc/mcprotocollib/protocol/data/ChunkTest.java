package org.geysermc.mcprotocollib.protocol.data;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.IntSet;
import org.geysermc.mcprotocollib.protocol.codec.MinecraftTypes;
import org.geysermc.mcprotocollib.protocol.data.game.chunk.BitStorage;
import org.geysermc.mcprotocollib.protocol.data.game.chunk.ChunkSection;
import org.geysermc.mcprotocollib.protocol.data.game.chunk.DataPalette;
import org.geysermc.mcprotocollib.protocol.data.game.chunk.PalettedWorldState;
import org.geysermc.mcprotocollib.protocol.data.game.chunk.palette.Palette;
import org.geysermc.mcprotocollib.protocol.data.game.chunk.palette.PaletteType;
import org.geysermc.mcprotocollib.protocol.data.game.chunk.palette.SingletonPalette;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ChunkTest {
    private static final Logger log = LoggerFactory.getLogger(ChunkTest.class);
    private final List<ChunkSection> chunkSectionsToTest = new ArrayList<>();
    PalettedWorldState paletteConfig = new PalettedWorldState(0, 30000, 0, 256, 0, IntSet.of());

    @BeforeEach
    public void setup() {
        chunkSectionsToTest.add(new ChunkSection(paletteConfig));

        ChunkSection section = new ChunkSection(paletteConfig);
        section.setBlock(0, 0, 0, 10);
        chunkSectionsToTest.add(section);

        SingletonPalette singletonPalette = new SingletonPalette(20);
        DataPalette dataPalette = new DataPalette(singletonPalette, null, PaletteType.BLOCK_STATE, paletteConfig);
        DataPalette biomePalette = new DataPalette(singletonPalette, null, PaletteType.BIOME, paletteConfig);
        section = new ChunkSection(4096, 0, dataPalette, biomePalette);
        chunkSectionsToTest.add(section);
    }

    @Test
    void fullResolutionBiomesKeepNextSectionAligned() {
        var buf = Unpooled.buffer();
        try {
            // Empty blocks, then 4096 one-bit biome indices. Only the first 64 use biome 5.
            buf.writeInt(0).writeByte(0).writeByte(0);
            buf.writeByte(1).writeByte(2).writeByte(5).writeByte(7);
            buf.writeLong(0);
            for (var i = 1; i < 64; i++) {
                buf.writeLong(-1L);
            }
            // A second section with singleton block and biome palettes.
            buf.writeInt(0).writeByte(0).writeByte(0).writeByte(0).writeByte(11);

            var first = MinecraftTypes.readChunkSection(buf, paletteConfig);
            var second = MinecraftTypes.readChunkSection(buf, paletteConfig);
            assertEquals(5, first.getBiome(15, 0, 3));
            assertEquals(7, first.getBiome(0, 0, 4));
            assertEquals(7, first.getBiome(15, 15, 15));
            assertEquals(11, second.getBiome(0, 0, 0));
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }
    }

    @Test
    void biomePalettesStayIndirectThroughEightBits() {
        var section = new ChunkSection(paletteConfig);
        for (var bits = 1; bits <= 8; bits++) {
            var size = 1 << bits;
            for (var i = 0; i < size; i++) {
                section.setBiome(i & 15, 15, i >> 4, i);
            }
            var buf = Unpooled.buffer();
            try {
                MinecraftTypes.writeDataPalette(buf, section.getBiomeData());
                assertEquals(bits, buf.getUnsignedByte(0));
                var decoded = MinecraftTypes.readDataPalette(buf, PaletteType.BIOME, paletteConfig);
                assertFalse(buf.isReadable());
                for (var i = 0; i < size; i++) {
                    assertEquals(i, decoded.get(i & 15, 15, i >> 4));
                }
            } finally {
                buf.release();
            }
        }
    }

    @Test
    public void testChunkSectionEncoding() {
        for (ChunkSection section : chunkSectionsToTest) {
            ByteBuf buf = Unpooled.buffer();
            MinecraftTypes.writeChunkSection(buf, section);
            ChunkSection decoded;
            try {
                decoded = MinecraftTypes.readChunkSection(buf, paletteConfig);
            } catch (Exception e) {
                log.error(section.toString(), e);
                throw e;
            }
            assertEquals(section.getBlockCount(), decoded.getBlockCount(), "Block count does not match original: " + section.getBlockCount() + " vs " + decoded.getBlockCount());
            Palette expectedBiomePalette = section.getBiomeData().getPalette();
            Palette biomePalette = decoded.getBiomeData().getPalette();
            assertEquals(expectedBiomePalette.size(), biomePalette.size(), "Biome palette size does not match original: " + expectedBiomePalette.size() + " vs " + biomePalette.size());
            for (int i = 0; i < expectedBiomePalette.size(); i++) {
                int expectedState = expectedBiomePalette.idToState(i);
                int state = biomePalette.idToState(i);
                assertEquals(expectedState, state, "Biome palette state does not match original: " + expectedState + " vs " + state);
            }
            assertEquals(section.getChunkData().getPalette().size(), decoded.getChunkData().getPalette().size(), "Chunk palette size does not match original: " + section.getChunkData().getPalette().size() + " vs " + decoded.getChunkData().getPalette().size());
            Palette expectedChunkPalette = section.getChunkData().getPalette();
            Palette chunkPalette = decoded.getChunkData().getPalette();
            for (int i = 0; i < expectedChunkPalette.size(); i++) {
                int expectedState = expectedChunkPalette.idToState(i);
                int state = chunkPalette.idToState(i);
                assertEquals(expectedState, state, "Chunk palette state does not match original: " + expectedState + " vs " + state);
            }
            BitStorage expectedBiomeStorage = section.getBiomeData().getStorage();
            BitStorage biomeStorage = decoded.getBiomeData().getStorage();
            if (expectedBiomeStorage == null) {
                assertNull(biomeStorage, "Biome storage is not null");
            } else {
                assertEquals(expectedBiomeStorage.getSize(), biomeStorage.getSize(), "Biome storage size does not match original: " + expectedBiomeStorage.getSize() + " vs " + biomeStorage.getSize());
                assertEquals(expectedBiomeStorage.getBitsPerEntry(), biomeStorage.getBitsPerEntry(), "Biome storage bits per entry does not match original: " + expectedBiomeStorage.getBitsPerEntry() + " vs " + biomeStorage.getBitsPerEntry());
                for (int i = 0; i < expectedBiomeStorage.getSize(); i++) {
                    long expectedValue = expectedBiomeStorage.get(i);
                    long value = biomeStorage.get(i);
                    assertEquals(expectedValue, value, "Biome storage value does not match original: " + expectedValue + " vs " + value);
                }
            }

            BitStorage expectedChunkStorage = section.getChunkData().getStorage();
            BitStorage chunkStorage = decoded.getChunkData().getStorage();
            if (expectedChunkStorage == null) {
                assertNull(chunkStorage, "Chunk storage is not null");
            } else {
                assertEquals(expectedChunkStorage.getSize(), chunkStorage.getSize(), "Chunk storage size does not match original: " + expectedChunkStorage.getSize() + " vs " + chunkStorage.getSize());
                assertEquals(expectedChunkStorage.getBitsPerEntry(), chunkStorage.getBitsPerEntry(), "Chunk storage bits per entry does not match original: " + expectedChunkStorage.getBitsPerEntry() + " vs " + chunkStorage.getBitsPerEntry());
                for (int i = 0; i < expectedChunkStorage.getSize(); i++) {
                    long expectedValue = expectedChunkStorage.get(i);
                    long value = chunkStorage.get(i);
                    assertEquals(expectedValue, value, "Chunk storage value does not match original: " + expectedValue + " vs " + value);
                }
            }
        }
    }

    @Test
    public void testDeepCopy() {
        for (ChunkSection section : chunkSectionsToTest) {
            ChunkSection copy = new ChunkSection(section);
            assertEquals(section, copy, "Deep copy does not match original: " + section + " vs " + copy);

            copy.setBlock(1, 1, 1, 10);
            assertNotEquals(section, copy, "Deep copy is not deep: " + section + " vs " + copy);
        }
    }
}
