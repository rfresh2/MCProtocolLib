package org.geysermc.mcprotocollib.protocol.data.game.chunk;

import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@AllArgsConstructor
@EqualsAndHashCode
public class ChunkSection {

    private static final int AIR = 0;

    private int blockCount;
    private int fluidCount;
    private DataPalette chunkData;
    private DataPalette biomeData;

    public ChunkSection(PalettedWorldState palettedWorldState) {
        this(0, 0, DataPalette.createForChunk(palettedWorldState), DataPalette.createForBiome(palettedWorldState));
    }

    public ChunkSection(ChunkSection original) {
        this(original.blockCount, original.fluidCount, new DataPalette(original.chunkData), new DataPalette(original.biomeData));
    }

    /// xyz in section relative coordinates
    /// i.e. from block coords: (x & 15, y & 15, z & 15)
    public int getBlock(int x, int y, int z) {
        return this.chunkData.get(x, y, z);
    }

    /// xyz in section relative coordinates
    /// i.e. from block coords: (x & 15, y & 15, z & 15)
    public void setBlock(int x, int y, int z, int state) {
        int curr = this.chunkData.set(x, y, z, state);
        if (state != AIR && curr == AIR) {
            if (chunkData.getPalettedWorldState().getFluidStates().contains(state)) {
                this.fluidCount++;
            } else {
                this.blockCount++;
            }
        } else if (state == AIR && curr != AIR) {
            if (chunkData.getPalettedWorldState().getFluidStates().contains(curr)) {
                this.fluidCount--;
            } else {
                this.blockCount--;
            }
        }
    }

    /// xyz in biome section relative coordinates. biomes are in smaller 4x4x4 sections
    /// i.e. from block coords: ((x / 4) & 3, (y / 4) & 3, (z / 4) & 3)
    public int getBiome(int x, int y, int z) {
        return this.biomeData.get(x, y, z);
    }

    /// xyz in biome section relative coordinates. biomes are in smaller 4x4x4 sections
    /// i.e. from block coords: ((x / 4) & 3, (y / 4) & 3, (z / 4) & 3)
    public void setBiome(int x, int y, int z, int state) {
        this.biomeData.set(x, y, z, state);
    }

    public boolean isBlockCountEmpty() {
        return this.blockCount == 0;
    }

    public boolean isFluidCountEmpty() {
        return this.fluidCount == 0;
    }
}
