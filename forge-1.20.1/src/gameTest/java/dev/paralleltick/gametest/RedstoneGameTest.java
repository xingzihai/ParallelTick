package dev.paralleltick.gametest;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/** The entire circuit fits within the 4x4 floor of test_room. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class RedstoneGameTest {
    private static final BlockPos HOPPER = new BlockPos(1, 2, 1);
    private static final BlockPos BARREL = HOPPER.below();
    private static final BlockPos LOCK = HOPPER.east();
    private static final BlockPos PISTON = new BlockPos(1, 1, 3);
    private static final BlockPos POWER = PISTON.west();
    private static final BlockPos HOME = PISTON.east();
    private static final BlockPos PUSHED = HOME.east();

    @GameTest(batch = "redstone", template = "test_room", timeoutTicks = 60)
    public static void hopperAndPiston(GameTestHelper test) {
        try {
            test.setBlock(BARREL, Blocks.BARREL);
            test.setBlock(LOCK, Blocks.REDSTONE_BLOCK);
            test.setBlock(HOPPER, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.DOWN));
            var source = (Container) test.getBlockEntity(HOPPER);
            source.setItem(0, new ItemStack(Items.DIAMOND, 4));
            test.setBlock(HOME, Blocks.IRON_BLOCK);
            test.setBlock(PISTON, Blocks.STICKY_PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.EAST));
            test.setBlock(POWER, Blocks.REDSTONE_BLOCK);
            for (int tick = 1; tick <= 40; tick++) {
                int elapsed = tick;
                test.runAtTickTime(tick, () -> checkTick(test, elapsed));
            }
        } catch (RuntimeException | AssertionError failure) {
            cleanup(test);
            throw failure;
        }
    }

    private static void checkTick(GameTestHelper test, int tick) {
        try {
            // Observe before changing power. A cooldown of eight ticks separates moves.
            test.assertBlockProperty(HOPPER, HopperBlock.ENABLED, (tick > 8 && tick <= 25) || tick > 36);
            int remaining = ((Container) test.getBlockEntity(HOPPER)).countItem(Items.DIAMOND);
            int received = ((Container) test.getBlockEntity(BARREL)).countItem(Items.DIAMOND);
            int expected = tick < 9 ? 0 : tick < 17 ? 1 : tick < 25 ? 2 : tick < 37 ? 3 : 4;
            test.assertTrue(remaining + received == 4 && received == expected,
                    "tick=" + tick + " hopper=" + remaining + " barrel=" + received + " expected=" + expected);
            if (tick == 8) {
                test.assertBlockProperty(PISTON, PistonBaseBlock.EXTENDED, true);
                test.assertBlockPresent(Blocks.PISTON_HEAD, HOME);
                test.assertBlockPresent(Blocks.IRON_BLOCK, PUSHED);
                test.setBlock(POWER, Blocks.AIR);
                test.setBlock(LOCK, Blocks.AIR);
            }
            if (tick == 16) {
                test.assertBlockProperty(PISTON, PistonBaseBlock.EXTENDED, false);
                test.assertBlockPresent(Blocks.IRON_BLOCK, HOME);
                test.assertBlockPresent(Blocks.AIR, PUSHED);
            }
            if (tick == 25) test.setBlock(LOCK, Blocks.REDSTONE_BLOCK);
            if (tick == 36) test.setBlock(LOCK, Blocks.AIR);
            if (tick == 40) {
                cleanup(test);
                System.out.println("PT_REDSTONE ticks=" + tick + " hopper=" + remaining + " barrel=" + received
                        + " transferTicks=9,17,25,37 pistonExtendedAt8=true pistonRetractedAt16=true");
                test.succeed();
            }
        } catch (RuntimeException | AssertionError failure) {
            cleanup(test);
            throw failure;
        }
    }

    private static void cleanup(GameTestHelper test) {
        // Clear inventories first so block removal cannot leak loose items into other batches.
        if (test.getBlockEntity(HOPPER) instanceof Container hopper) hopper.clearContent();
        if (test.getBlockEntity(BARREL) instanceof Container barrel) barrel.clearContent();
        for (BlockPos pos : new BlockPos[]{HOPPER, BARREL, LOCK, POWER, PISTON, HOME, PUSHED}) {
            test.setBlock(pos, Blocks.AIR);
        }
    }
}
