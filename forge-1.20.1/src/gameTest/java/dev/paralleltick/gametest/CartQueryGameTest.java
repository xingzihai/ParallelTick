package dev.paralleltick.gametest;

import dev.paralleltick.forge.LiveSort;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Minecart;
import net.minecraft.world.entity.vehicle.MinecartChest;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;

@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class CartQueryGameTest {
    @GameTest(batch="zzz_carts", template="test_room", timeoutTicks=100)
    public static void cartOrder(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        var origin = test.absolutePos(BlockPos.ZERO);
        int x = (origin.getX() & ~15)+16, z = (origin.getZ() & ~15)+8;
        var pushed = new ArrayList<Entity>();
        var entities = new ArrayList<Entity>();
        String before = LiveSort.stats();
        try {
            ArmorStand stand = new ArmorStand(EntityType.ARMOR_STAND,level);
            stand.setNoGravity(true);
            stand.setPos(x, 210, z);
            entities.add(stand);
            test.assertTrue(level.addFreshEntity(stand), "Stand spawn failed");
            for (int i=0; i<12; i++) {
                Minecart cart = new Minecart(level,x+(i%2==0 ? .2 : -.2),210,z) {
                    @Override public void push(Entity e) {
                        if (e == stand) pushed.add(this);
                    }
                };
                entities.add(cart);
                test.assertTrue(level.addFreshEntity(cart), "Cart spawn failed");
            }
            MinecartChest chest = new MinecartChest(level,x,210,z) {
                @Override public void push(Entity e) { if (e==stand) pushed.add(this); }
            };
            entities.add(chest);
            test.assertTrue(level.addFreshEntity(chest),"Chest cart spawn failed");
            int compared=0;
            for (int i=0; i<32; i++) {
                if (i==16) for (int j=1; j<=12; j++) entities.get(j).discard();
                if (i<16) entities.get(1+i%12).setPos(x+(i%3==0 ? .6 : i%3==1 ? -.1 : 1.5),210,z);
                if (i==24) {
                    Minecart added = new Minecart(level,x-.1,210,z) {
                        @Override public void push(Entity e) { if (e==stand) pushed.add(this); }
                    };
                    entities.add(added);
                    test.assertTrue(level.addFreshEntity(added),"Replacement spawn failed");
                }
                List<Entity> expected = level.getEntities(stand,stand.getBoundingBox(),
                        e -> e instanceof AbstractMinecart c && c.canBeRidden() && stand.distanceToSqr(e)<=.2);
                pushed.clear();
                stand.tick();
                test.assertTrue(pushed.equals(expected),"Push order at step "+i);
                if (i>=16) test.assertTrue(expected.size()==(i<24 ? 0 : 1),"Stale membership");
                compared += expected.size();
            }
            String after = LiveSort.stats();
            boolean live = after.contains("live=true");
            long calls = BudgetChecks.count(after,"cartQueries")-BudgetChecks.count(before,"cartQueries");
            test.assertTrue(calls==(live ? 32 : 0) && compared>32,"Missing cart queries "+calls);
            System.out.println("PT_CART live="+live+" checks=32 indexed="+calls+" pushed="+compared+" mismatches=0");
        } finally {
            entities.forEach(Entity::discard);
        }
        test.succeed();
    }
}
