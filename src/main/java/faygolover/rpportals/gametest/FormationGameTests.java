package faygolover.rpportals.gametest;

import faygolover.rpmedicine.entity.MedCartEntity;
import faygolover.rpmedicine.registry.ModEntities;
import faygolover.rpportals.MedicineCompat;
import faygolover.rpportals.PortalFormation;
import faygolover.rpportals.PortalFrame;
import faygolover.rpportals.PortalServer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.TestFunction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;

import java.util.ArrayList;
import java.util.List;

/**
 * Строй с транспортом через портал (26.11.2026, запрос 1). Все сочетания: транспорт (кресло с сидящим, каталка с
 * лежащим, грузовая тележка с полным грузом, кресло, которым правит сам сидящий) × заход (транспортом вперёд, спиной,
 * боком) × то же измерение или Незер × портал на стене или свободный. Шаблон стоит на блок выше точки отсчёта
 * помощника: пол — y = 1, стоят на y = 2. Порталы — пары плоскостей: вход в зале
 * {@code hall} смотрит на +Z, выход — тоже на +Z (переход с разворотом на 180°), стена — сразу за плоскостью.
 * <p>
 * Строй ставится так, что плоскости касается только его самый ближний край (у стены дальше и не подойти), и это
 * само по себе должно запускать переход ({@link PortalFormation#trigger}); за 0,3 блока до плоскости — ещё нет.
 * После перехода: все в том же измерении, что и выход; хватка, седок и груз на месте; расположение и повороты
 * относительно портала прежние; все перед плоскостью выхода и не в стене; тележку везут дальше.
 */
@GameTestHolder("rpportals")
public final class FormationGameTests {
    private FormationGameTests() {}

    private static final String HALL = "rpportals:hall";
    private static final double W = 4, H = 3;

    enum Kind { CHAIR, STRETCHER, CARGO, SELF }

    enum Way { FORWARD, BACKWARD, SIDEWAYS }

    @GameTestGenerator
    public static List<TestFunction> formations() {
        List<TestFunction> out = new ArrayList<>();
        int room = 0;
        for (Kind k : Kind.values())
            for (Way w : Way.values()) {
                if (k == Kind.SELF && w == Way.SIDEWAYS) continue;   // кресло само боком не едет
                for (boolean nether : new boolean[]{false, true})
                    for (boolean wall : new boolean[]{true, false}) {
                        int idx = nether ? room++ : -1;
                        String name = "formation_" + k.name().toLowerCase() + "_" + w.name().toLowerCase()
                                + (nether ? "_nether" : "_same") + (wall ? "_wall" : "_open");
                        out.add(new TestFunction("rpportals_formation_" + k.name().toLowerCase(), name, HALL, 200, 0, true,
                                h -> run(h, k, w, nether, wall, idx)));
                    }
            }
        return out;
    }

    private static void run(GameTestHelper h, Kind kind, Way way, boolean nether, boolean wall, int room) {
        ServerLevel from = h.getLevel();
        ServerLevel to = nether ? from.getServer().getLevel(Level.NETHER) : from;
        PortalFrame f = new PortalFrame(h.absoluteVec(new Vec3(5.5, 2, 6)), 0f, W, H);
        PortalFrame t;
        if (wall) wall(h, 2);
        if (nether) {
            BlockPos base = new BlockPos(64 + 16 * room, 100, 64);
            room(to, base, wall);
            t = new PortalFrame(Vec3.atLowerCornerOf(base).add(5.5, 1, 6), 0f, W, H);
        } else {
            if (wall) wall(h, 14);
            t = new PortalFrame(h.absoluteVec(new Vec3(17.5, 2, 6)), 0f, W, H);
        }

        EntityType<MedCartEntity> type = switch (kind) {
            case CHAIR, SELF -> ModEntities.WHEELCHAIR.get();
            case STRETCHER -> ModEntities.STRETCHER.get();
            case CARGO -> ModEntities.CARGO_CART.get();
        };
        MedCartEntity c = type.create(from);
        Vec3 start = h.absoluteVec(new Vec3(5.5, 2, 9));
        c.moveTo(start.x, start.y, start.z, 0, 0);
        from.addFreshEntity(c);
        ServerPlayer rider = kind == Kind.CARGO ? null : CrossingGameTests.player(h, 5.5, 9, 2);
        ServerPlayer pusher = kind == Kind.SELF ? null : CrossingGameTests.player(h, 5.5, 10.5, 2);
        if (rider != null) {
            c.interact(rider, InteractionHand.MAIN_HAND);
            h.assertTrue(rider.getVehicle() == c, "седок на месте");
        }
        if (kind == Kind.CARGO)
            for (int i = 0; i < MedCartEntity.CARGO_SLOTS; i++) c.cargoInventory().setItem(i, new ItemStack(Items.COBBLESTONE, i + 1));

        // Строй: везущий смотрит по ходу (вперёд), от плоскости (спиной) или вдоль неё (боком), транспорт перед ним на
        // длине рук; у каталки спиной — хватка спереди (тянут за головной торец).
        boolean front = kind == Kind.STRETCHER && way == Way.BACKWARD;
        float yaw = switch (way) {
            case FORWARD -> 180f;
            case BACKWARD -> 0f;
            case SIDEWAYS -> 90f;
        };
        double reach = kind == Kind.STRETCHER ? 1.5 : kind == Kind.CARGO ? 0.95 : 1.0;
        Vec3 fwd = Vec3.directionFromRotation(0, yaw);
        Vec3 p0 = start, c0 = start;
        if (pusher != null) {
            c0 = start.add(fwd.scale(reach / 2));
            p0 = start.subtract(fwd.scale(reach / 2));
            pusher.moveTo(p0.x, p0.y, p0.z, yaw, 0);
            h.assertTrue(c.grab(pusher, front), "взялся за ручки");
        }
        place(c, c0, yaw + (front ? 180f : 0f));
        if (kind == Kind.SELF) h.assertTrue(c.getControllingPassenger() == rider, "правит сам");

        // Подвести к плоскости: за 0,3 — ещё не переход, вплотную (касание рамкой) — переход.
        List<Entity> members = members(c, pusher);
        approach(c, pusher, members, f, 0.3);
        h.assertTrue(PortalFormation.trigger(f, false, members) == 0, "за 0,3 блока до плоскости перехода нет");
        approach(c, pusher, members, f, 0.01);
        h.assertTrue(PortalFormation.trigger(f, false, members) == 1, "рамка коснулась плоскости — переход");
        if (wall) for (Entity e : members) h.assertTrue(clear(from, e.getBoundingBox()), "до перехода не в стене: " + e);

        Entity lead = pusher != null ? pusher : c;
        Vec3 lead0 = f.toLocal(lead.position()), cart0 = f.toLocal(c.position());
        float turn0 = pusher != null ? Mth.wrapDegrees(c.getYRot() - pusher.getYRot()) : 0f;
        float cartYaw0 = c.getYRot();
        ServerPlayer driver = pusher != null ? pusher : rider;
        PortalServer.cross(driver, to, f, t, lead.position(), driver.getYRot(), 0f, !nether, 1, null, 10);

        MedCartEntity now = pusher != null ? MedCartEntity.pushedBy(pusher) : rider.getVehicle() instanceof MedCartEntity m ? m : null;
        h.assertTrue(now != null && !now.isRemoved() && now.level() == to, "транспорт по ту сторону");
        if (pusher != null) {
            h.assertTrue(pusher.level() == to && now.pusher() == pusher, "везущий там же и везёт");
            h.assertTrue(MedicineCompat.heldFromFront(now, pusher) == front, "хватка та же (спереди: " + front + ")");
            h.assertTrue(Math.abs(Mth.wrapDegrees(now.getYRot() - pusher.getYRot() - turn0)) < 1, "поворот транспорта к везущему тот же");
        } else {
            h.assertTrue(now.getControllingPassenger() == rider, "правит сам и дальше");
        }
        h.assertTrue(Math.abs(Mth.wrapDegrees(now.getYRot() - cartYaw0 - PortalFrame.yawDelta(f, t))) < 1, "транспорт повернулся вместе с порталом");
        if (rider != null) {
            h.assertTrue(rider.level() == to && rider.getVehicle() == now, "седок на месте");
            h.assertTrue(rider.position().distanceTo(now.position()) < 1.5, "седок там же, где транспорт");
        }
        if (kind == Kind.CARGO) {
            for (int i = 0; i < MedCartEntity.CARGO_SLOTS; i++) {
                ItemStack st = now.cargoInventory().getItem(i);
                h.assertTrue(st.is(Items.COBBLESTONE) && st.getCount() == i + 1, "груз: слот " + i + " = " + st);
            }
        }
        // Расположение относительно портала: как было, отражённое переходом (−x, −z), с общим сдвигом строя.
        Entity leadNow = pusher != null ? pusher : now;
        Vec3 was = cart0.subtract(lead0), is = t.toLocal(now.position()).subtract(t.toLocal(leadNow.position()));
        h.assertTrue(Math.abs(is.x + was.x) < 0.05 && Math.abs(is.z + was.z) < 0.05,
                "расположение то же: было " + fmt(was) + ", стало " + fmt(is));
        // Все перед плоскостью выхода и не в стене.
        for (Entity e : members(now, pusher)) {
            AABB b = e.getBoundingBox();
            double depth = t.toLocal(b.getCenter()).z - b.getZsize() / 2;
            h.assertTrue(depth > 0.1, "перед плоскостью выхода: " + e + " край " + depth);
            h.assertTrue(clear(to, b), "не в стене: " + e);
        }
        now.tick();
        if (pusher != null) h.assertTrue(now.pusher() == pusher, "после тика везёт дальше");

        if (pusher != null) now.release();
        if (rider != null) MedCartEntity.unseat(rider);
        now.discard();
        if (rider != null) CrossingGameTests.remove(h, rider);
        if (pusher != null) CrossingGameTests.remove(h, pusher);
        h.succeed();
    }

    /** Строй: тот, кто идёт сам (везущий), транспорт и его седоки. */
    private static List<Entity> members(MedCartEntity c, ServerPlayer pusher) {
        List<Entity> out = new ArrayList<>();
        if (pusher != null) out.add(pusher);
        out.add(c);
        c.getIndirectPassengers().forEach(out::add);
        return out;
    }

    /** Сдвинуть строй по −Z так, чтобы ближний к плоскости край был в {@code gap} от неё. */
    private static void approach(MedCartEntity c, ServerPlayer pusher, List<Entity> members, PortalFrame f, double gap) {
        double near = Double.MAX_VALUE;
        for (Entity e : members) {
            AABB b = e.getBoundingBox();
            near = Math.min(near, f.toLocal(b.getCenter()).z - b.getZsize() / 2);
        }
        Vec3 d = new Vec3(0, 0, gap - near);
        if (pusher != null) pusher.moveTo(pusher.getX() + d.x, pusher.getY(), pusher.getZ() + d.z, pusher.getYRot(), 0);
        place(c, c.position().add(d), c.getYRot());
    }

    private static void place(MedCartEntity c, Vec3 at, float yaw) {
        c.setYRot(yaw);
        c.teleportTo(at.x, at.y, at.z);   // седоки — следом
    }

    /** Рамка не задевает блоков; низ на 0,1 не в счёт — сидящий в кресле по модели чуть уходит в пол. */
    private static boolean clear(ServerLevel level, AABB box) {
        AABB b = box.deflate(1.0E-4);
        return !level.getBlockCollisions(null, b.setMinY(Math.min(b.minY + 0.1, b.maxY))).iterator().hasNext();
    }

    /** Стена сразу за плоскостью (лицо стены = плоскость z = 6), шире и выше проёма. */
    private static void wall(GameTestHelper h, int x0) {
        for (int x = x0; x < x0 + 8; x++)
            for (int y = 2; y <= 5; y++) h.setBlock(new BlockPos(x, y, 5), Blocks.STONE);
    }

    /** Комната в Незере (своя у каждого теста): каменная коробка 12×5×12 внутри, при {@code wall} — стена за выходом. */
    private static void room(ServerLevel lvl, BlockPos base, boolean wall) {
        BlockState stone = Blocks.STONE.defaultBlockState(), air = Blocks.AIR.defaultBlockState();
        for (int x = -1; x <= 12; x++)
            for (int y = 0; y <= 6; y++)
                for (int z = -1; z <= 12; z++) {
                    boolean shell = x == -1 || x == 12 || z == -1 || z == 12 || y == 0 || y == 6;
                    boolean w = wall && z == 5 && x >= 2 && x <= 9 && y >= 1 && y <= 4;
                    lvl.setBlock(base.offset(x, y, z), shell || w ? stone : air, 2 | 16);
                }
    }

    private static String fmt(Vec3 v) {
        return String.format("(%.2f, %.2f)", v.x, v.z);
    }
}
