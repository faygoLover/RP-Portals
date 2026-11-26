package faygolover.rpportals;

import faygolover.rpcore.gm.GmTeleport;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Строй через портал (26.11.2026, запрос 1): везущий, транспорт RP Medicine (кресло, каталка, грузовая тележка) и
 * седоки идут разом и как стояли. Общее для клиента и сервера — оба считают одинаково:
 * <ul>
 *   <li>{@link #trigger} — переход запускает любой участник: рамка (габарит) коснулась плоскости или центр её пересёк;</li>
 *   <li>{@link #place} — все через преобразование портала как есть, затем весь строй выдвигается вперёд по нормали
 *       выхода, пока самый глубокий не окажется перед плоскостью с запасом {@link #MARGIN}; затем место без стен
 *       для всего строя разом, а если его нет — сдвиг вдоль выхода.</li>
 * </ul>
 * Участник — самостоятельно стоящая сущность (игрок, транспорт); седоки транспорта идут с ним и учитываются его габаритом.
 */
public final class PortalFormation {
    private PortalFormation() {}

    /** Насколько близко к плоскости рамка считается коснувшейся (у стены её останавливает сама стена). */
    public static final double TOUCH = 0.05;
    /** Запас перед плоскостью выхода для самого глубокого участника. */
    public static final double MARGIN = 0.15;
    /** Седок может уходить в пол модели на столько (сиденье кресла ниже его рамы) — это не стена. */
    private static final double RIDER_FLOOR = 0.25;
    /** Сдвиги вдоль выхода, если строй на месте упирается в стены. */
    private static final double[] ALONG = {0, 0.25, -0.25, 0.5, -0.5, 0.75, -0.75, 1, -1, 1.5, -1.5, 2, -2};

    /** Участник: сущность и где она стоит (у ведущего — по его клиенту). Седоки — {@code e.getPassengers()}. */
    public record Unit(Entity e, Vec3 pos) {
        public static Unit of(Entity e) {
            return new Unit(e, e.position());
        }

        /** Габарит участника и всех его седоков, если бы он стоял в {@link #pos}. */
        List<AABB> boxes() {
            Vec3 d = pos.subtract(e.position());
            List<AABB> out = new ArrayList<>(2);
            out.add(e.getBoundingBox().move(d));
            for (Entity r : e.getIndirectPassengers()) out.add(r.getBoundingBox().move(d));
            return out;
        }
    }

    /**
     * Куда ставить участников: {@code dest.get(i)} — место {@code units.get(i)} (ноги), строй уже выдвинут из
     * плоскости выхода и проверен на стены. {@code fits} — нашлось место без стен (иначе — выдвинут, но как есть).
     */
    public record Placement(List<Vec3> dest, Vec3 offset, boolean fits) {}

    /**
     * Коснулся ли кто-то из строя плоскости: +1 — с лица, −1 — с обратной стороны (только при {@code both}), 0 — нет.
     * Рамка: середина в проёме по ширине и высоте, ближний край не дальше {@link #TOUCH} от плоскости, сама середина
     * ещё перед ней. Центр: отрезок «прошлый тик → сейчас» пересёк плоскость в проёме ({@code PortalBlockEntity#crossed}).
     */
    public static int trigger(PortalFrame f, boolean both, List<Entity> entities) {
        for (Entity e : entities) {
            int s = touches(f, both, e.getBoundingBox());
            if (s != 0) return s;
            Vec3 now = e.position().add(0, 0.1, 0), before = new Vec3(e.xo, e.yo + 0.1, e.zo);
            s = crossed(f, both, before, now);
            if (s != 0) return s;
        }
        return 0;
    }

    /** Только касание рамкой (сервер, страховка: строй стоит у плоскости, а клиент не перенёс). */
    public static int touching(PortalFrame f, boolean both, List<Entity> entities) {
        for (Entity e : entities) {
            int s = touches(f, both, e.getBoundingBox());
            if (s != 0) return s;
        }
        return 0;
    }

    /** Рамка {@code box} у плоскости {@code f}: +1 с лица, −1 с обратной стороны, 0 — нет. */
    public static int touches(PortalFrame f, boolean both, AABB box) {
        Vec3 c = f.toLocal(box.getCenter());
        double depth = extent(f, box);
        double bottom = box.minY - f.origin().y, top = box.maxY - f.origin().y;
        if (Math.abs(c.x) > f.width() / 2 + TOUCH || top <= 0 || bottom >= f.height()) return 0;
        if (c.z > 0 && c.z - depth <= TOUCH) return 1;
        if (both && c.z < 0 && c.z + depth >= -TOUCH) return -1;
        return 0;
    }

    /** Как {@code PortalBlockEntity#crossed}, но со стороной: +1 — вошёл в лицо, −1 — в обратную сторону. */
    public static int crossed(PortalFrame f, boolean both, Vec3 before, Vec3 now) {
        Vec3 a = f.toLocal(before), b = f.toLocal(now);
        int side = a.z > 0 && b.z <= 0 ? 1 : both && a.z < 0 && b.z >= 0 ? -1 : 0;
        if (side == 0) return 0;
        double t = a.z / (a.z - b.z);
        return f.inside(a.add(b.subtract(a).scale(t)), 0.05) ? side : 0;
    }

    /** Полутолщина рамки вдоль нормали плоскости. */
    static double extent(PortalFrame f, AABB box) {
        Vec3 n = f.normal();
        return box.getXsize() / 2 * Math.abs(n.x) + box.getZsize() / 2 * Math.abs(n.z);
    }

    /**
     * Строй {@code units} входит в {@code f} со стороны {@code side} и выходит из {@code t} в мире {@code to}: все через
     * преобразование портала, затем выдвинуть, затем место без стен. Высоту каждого участника поднимает
     * {@code GmTeleport.safeSpot} (ковёр, плита) — горизонталь у всех общая.
     */
    public static Placement place(Level to, PortalFrame f, PortalFrame t, int side, List<Unit> units) {
        int s = side < 0 ? -1 : 1;
        Vec3 n = t.normal();
        List<Vec3> mapped = new ArrayList<>(units.size());
        List<List<AABB>> boxes = new ArrayList<>(units.size());
        double push = 0;
        for (Unit u : units) {
            Vec3 m = PortalFrame.mapPoint(f, t, u.pos);
            mapped.add(m);
            List<AABB> bs = new ArrayList<>();
            for (AABB b : u.boxes()) {
                Vec3 c = b.getCenter();
                AABB at = b.move(PortalFrame.mapPoint(f, t, c).subtract(c));
                bs.add(at);
                // Глубина края за плоскостью выхода (в сторону, откуда вышли бы назад).
                double z = t.toLocal(at.getCenter()).z * s - extent(t, at);
                push = Math.max(push, MARGIN - z);
            }
            boxes.add(bs);
        }
        Vec3 base = n.scale(push * s);
        Vec3 r = t.right();
        for (double a : ALONG) {
            Vec3 off = base.add(r.scale(a));
            List<Vec3> dest = free(to, units, mapped, boxes, off);
            if (dest != null) return new Placement(dest, off, true);
        }
        List<Vec3> dest = new ArrayList<>(units.size());
        for (int i = 0; i < units.size(); i++) dest.add(GmTeleport.safeSpot(units.get(i).e, to, mapped.get(i).add(base)));
        return new Placement(dest, base, false);
    }

    /**
     * Все участники со сдвигом {@code off} (и подъёмом каждого на пол) — без стен; иначе null. Седоков (второй и
     * дальше габарит участника) проверяем без нижних {@link #RIDER_FLOOR}: сидящий в кресле по модели чуть уходит в пол.
     */
    private static List<Vec3> free(Level to, List<Unit> units, List<Vec3> mapped, List<List<AABB>> boxes, Vec3 off) {
        List<Vec3> dest = new ArrayList<>(units.size());
        for (int i = 0; i < units.size(); i++) {
            Entity e = units.get(i).e;
            Vec3 want = mapped.get(i).add(off);
            Vec3 safe = GmTeleport.safeSpot(e, to, want);
            double lift = safe.y - want.y;
            List<AABB> bs = boxes.get(i);
            for (int k = 0; k < bs.size(); k++) {
                AABB b = bs.get(k).move(off.x, off.y + lift, off.z).deflate(1.0E-7);
                if (k > 0) b = b.setMinY(Math.min(b.minY + RIDER_FLOOR, b.maxY - 0.1));
                if (to.getBlockCollisions(e, b).iterator().hasNext()) return null;
            }
            dest.add(safe);
        }
        return dest;
    }
}
