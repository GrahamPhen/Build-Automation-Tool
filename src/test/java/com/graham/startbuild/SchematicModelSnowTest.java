package com.graham.startbuild;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SchematicModelSnowTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test void snowGoesOnOpenOwnGroundOnly() {
        var m = SchematicModel.blank(4, 4, 1);
        m.groundLayer = 0;
        m.states[m.index(0, 0, 0)] = Blocks.GRASS_BLOCK.defaultBlockState();   // open lawn: snow
        m.states[m.index(1, 0, 0)] = Blocks.GRASS_BLOCK.defaultBlockState();   // under an eave: none
        m.states[m.index(1, 3, 0)] = Blocks.OAK_PLANKS.defaultBlockState();
        m.states[m.index(2, 0, 0)] = Blocks.GRASS_BLOCK.defaultBlockState();   // a flower on it: none
        m.states[m.index(2, 1, 0)] = Blocks.POPPY.defaultBlockState();
        m.states[m.index(3, 0, 0)] = Blocks.STONE_BRICKS.defaultBlockState();  // a path / floor: none
        m.solidCount = 6;

        assertEquals(1, m.snowOverOwnGround());
        assertTrue(m.at(0, 1, 0).is(Blocks.SNOW));
        assertTrue(m.at(1, 1, 0).isAir());
        assertTrue(m.at(2, 1, 0).is(Blocks.POPPY));
        assertTrue(m.at(3, 1, 0).isAir());
        assertEquals(7, m.solidCount);
        assertEquals(0, m.snowOverOwnGround(), "a second call adds nothing");
    }
}
