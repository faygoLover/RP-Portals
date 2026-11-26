package faygolover.rpportals.client;

import faygolover.rpportals.PortalBlockEntity;
import faygolover.rpportals.PortalClientSet;
import faygolover.rpportals.PortalFormation;
import faygolover.rpportals.PortalFrame;
import faygolover.rpportals.MedicineCompat;
import faygolover.rpportals.PortalNet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Клиент: переход через портал. Бесшовно: в конце тика игрока клиент проверяет, пересёк ли он плоскость, и сразу
 * переносит себя сам — место, взгляд и скорость, и «прошлые» значения для плавной отрисовки, — а серверу сообщает,
 * где пересёк и куда встал. Сервер ставит игрока на своё место и доводит без рывка ({@code PortalServer}). В другое
 * измерение — обычный перенос сервером, с затемнением.
 * <p>
 * С транспортом RP Medicine (везёт каталку, кресло, тележку или сам правит креслом) — строем ({@link PortalFormation},
 * тем же расчётом, что и сервер): переход запускает любой участник, чья рамка коснулась плоскости (или центр её
 * пересёк), — транспорт вперёд, сам спиной или боком. Все через портал как стояли, затем строй выдвигается из
 * плоскости выхода и встаёт без стен.
 */
public final class PortalCrossing {
    private PortalCrossing() {}

    private static int cooldown;
    static int fadeTicks;

    static void onClientTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        if (fadeTicks > 0) fadeTicks--;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) return;
        if (cooldown > 0) {
            cooldown--;
            return;
        }
        if (p.isSpectator()) return;
        // Сидит — переходит только кресло, которым он правит сам (его ведёт этот клиент); остальной транспорт — нет.
        Entity mover = p;
        if (p.isPassenger()) {
            Entity v = p.getRootVehicle();
            if (!MedicineCompat.isCart(v) || !v.isControlledByLocalInstance()) return;
            mover = v;
        }
        Vec3 now = mover.position().add(0, 0.1, 0);
        Vec3 before = new Vec3(mover.xo, mover.yo + 0.1, mover.zo);
        Entity cart = null;
        List<Entity> members = null;
        for (PortalBlockEntity be : PortalClientSet.snapshot()) {
            if (be.isRemoved() || be.getLevel() != mc.level || !be.linked()) continue;
            PortalFrame f = be.frame();
            double reach = Math.max(be.width, be.height) + 3;
            if (now.distanceToSqr(f.origin()) > reach * reach) continue;
            boolean both = "both".equals(be.sides);
            if (members == null) {
                cart = mover == p ? MedicineCompat.pushedCart(p) : null;
                members = members(mover, cart);
            }
            boolean formation = mover != p || cart != null;
            int side = formation ? PortalFormation.trigger(f, both, members) : PortalFormation.crossed(f, both, before, now);
            if (side == 0) continue;
            cross(p, mover, cart, be, f, side);
            cooldown = 5;
            return;
        }
    }

    /** Участники строя с седоками: тот, кто движется (игрок или кресло), и транспорт, который игрок везёт. */
    private static List<Entity> members(Entity mover, Entity cart) {
        List<Entity> out = new ArrayList<>();
        out.add(mover);
        mover.getIndirectPassengers().forEach(out::add);
        if (cart != null) {
            out.add(cart);
            cart.getIndirectPassengers().forEach(out::add);
        }
        return out;
    }

    private static void cross(LocalPlayer p, Entity mover, Entity cart, PortalBlockEntity be, PortalFrame f, int side) {
        PortalFrame t = be.linkFrame;
        boolean vehicle = mover != p;
        boolean sameDim = be.linkDim.equals(p.level().dimension());
        Vec3 at = mover.position();
        float yaw = p.getYRot(), pitch = p.getXRot();
        if (!sameDim) {
            PortalNet.CHANNEL.sendToServer(new PortalNet.Cross(be.getBlockPos(), at, yaw, pitch, false, vehicle, side, null));
            fadeTicks = 12;
            return;
        }
        float dy = PortalFrame.yawDelta(f, t);
        if (!vehicle && cart == null) {
            shift(p, f, t, dy, Vec3.ZERO);
            // Точка прибытия в полу (портал цели ниже пола, ковёр, плита) — поднять на пол, как поднимет сервер.
            Vec3 here = p.position();
            double lift = faygolover.rpcore.gm.GmTeleport.safeSpot(p, p.level(), here).y - here.y;
            if (lift > 1e-6) raise(p, lift);
        } else {
            // Строй: тот же расчёт, что у сервера, — через портал как стояли, выдвинуть, без стен.
            List<PortalFormation.Unit> units = new ArrayList<>();
            units.add(PortalFormation.Unit.of(mover));
            if (cart != null) units.add(PortalFormation.Unit.of(cart));
            PortalFormation.Placement pl = PortalFormation.place(p.level(), f, t, side, units);
            for (int i = 0; i < units.size(); i++) {
                Entity u = units.get(i).e();
                Vec3 extra = pl.dest().get(i).subtract(PortalFrame.mapPoint(f, t, u.position()));
                shift(u, f, t, dy, extra);
                // Сидящий в кресле, которым правит, — с креслом (место ему поставит кресло, здесь — для плавного кадра).
                if (vehicle && i == 0) shift(p, f, t, dy, extra);
            }
        }
        p.yBob += dy;
        p.yBobO += dy;
        PortalNet.CHANNEL.sendToServer(new PortalNet.Cross(be.getBlockPos(), at, yaw, pitch, true, vehicle, side, mover.position()));
    }

    /**
     * Перенести сущность через портал {@code f → t} и ещё на {@code extra} (выдвижение строя, подъём на пол): место,
     * «прошлые» места (плавный кадр), скорость, взгляд.
     */
    private static void shift(Entity e, PortalFrame f, PortalFrame t, float dy, Vec3 extra) {
        Vec3 dest = PortalFrame.mapPoint(f, t, e.position()).add(extra);
        Vec3 prev = PortalFrame.mapPoint(f, t, new Vec3(e.xo, e.yo, e.zo)).add(extra);
        Vec3 old = PortalFrame.mapPoint(f, t, new Vec3(e.xOld, e.yOld, e.zOld)).add(extra);
        e.setDeltaMovement(PortalFrame.mapDir(f, t, e.getDeltaMovement()));
        e.setPos(dest.x, dest.y, dest.z);
        e.xo = prev.x;
        e.yo = prev.y;
        e.zo = prev.z;
        e.xOld = old.x;
        e.yOld = old.y;
        e.zOld = old.z;
        e.setYRot(e.getYRot() + dy);
        e.yRotO += dy;
        if (e instanceof LivingEntity le) {
            le.yBodyRot += dy;
            le.yBodyRotO += dy;
            le.yHeadRot += dy;
            le.yHeadRotO += dy;
        }
    }

    private static void raise(Entity e, double dy) {
        e.setPos(e.getX(), e.getY() + dy, e.getZ());
        e.yo += dy;
        e.yOld += dy;
        if (e.getDeltaMovement().y < 0) e.setDeltaMovement(e.getDeltaMovement().multiply(1, 0, 1));
    }

    /** Сервер: сущность прошла портал — сразу туда, без скольжения и без интерполяции через полкарты. */
    public static void onJump(PortalNet.Jump m) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        Entity e = mc.level.getEntity(m.id());
        // Себя и кресло, которым правит сам, клиент уже перенёс.
        if (e == null || e == mc.player || (e == mc.player.getRootVehicle() && e.isControlledByLocalInstance())) return;
        place(e, m.x(), m.y(), m.z(), m.yaw());
        // Ожидающая плавная подводка (пакеты до переноса) — в ту же точку.
        if (e instanceof LivingEntity le) le.lerpTo(m.x(), m.y(), m.z(), m.yaw(), le.getXRot(), 1, true);
    }

    private static void place(Entity e, double x, double y, double z, float yaw) {
        e.syncPacketPositionCodec(x, y, z);
        e.setPos(x, y, z);
        e.xo = e.xOld = x;
        e.yo = e.yOld = y;
        e.zo = e.zOld = z;
        float dy = yaw - e.getYRot();
        e.setYRot(yaw);
        e.yRotO += dy;
        if (e instanceof LivingEntity le) {
            le.yBodyRot += dy;
            le.yBodyRotO += dy;
            le.yHeadRot += dy;
            le.yHeadRotO += dy;
        }
    }

    static void clear() {
        cooldown = 0;
        fadeTicks = 0;
    }
}
