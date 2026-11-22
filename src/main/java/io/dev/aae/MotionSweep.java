package io.dev.aae;

import java.math.BigInteger;

/** 第二半周期的同步轨迹几何。半径用十六分之一格表示，便于精确处理相切。 */
final class MotionSweep {
    static final int ATOM_RADIUS = 6;           // 0.375 格
    static final int BASE_RADIUS = 4;           // 0.25 格
    static final int TRANSIENT_ATOM_RADIUS = 3; // 0.1875 格

    private static final int RADIUS_SCALE = 16;
    private static final double QUARTER = Math.PI / 2.0;
    private static final double DISTANCE_RESOLUTION = 1e-12;

    private MotionSweep() {}

    /** turn 为 0（直线或静止）、1（顺时针）或 -1（逆时针）。 */
    record Path(GridPoint start, GridPoint end, GridPoint pivot, int turn) {
        static Path line(GridPoint start, GridPoint end) {
            return new Path(start, end, null, 0);
        }

        static Path arc(GridPoint start, GridPoint end, GridPoint pivot, int turn) {
            return start.equals(end) ? line(start, end) : new Path(start, end, pivot, turn < 0 ? -1 : 1);
        }

        boolean moves() {
            return !start.equals(end);
        }

        /** 检查旋转圆弧的内部极值；直线端点已由模拟器检查，凸棋盘内不会中途出界。 */
        boolean sweepsOutside(BoardLimit board) {
            if (turn == 0) {
                return false;
            }
            long dx = Math.subtractExact(start.x(), pivot.x());
            long dy = Math.subtractExact(start.y(), pivot.y());
            return exceedsSide(-turn * Long.signum(dy), -Long.signum(dx), pivot.x(), board.width() - 1, dx, dy)
                    || exceedsSide(turn * Long.signum(dx), -Long.signum(dy), pivot.y(), board.height() - 1, dx, dy);
        }
    }

    record Collider(Path path, int radius) {
        boolean moves() {
            return path.moves();
        }
    }

    private static boolean exceedsSide(int initialSpeed, int finalSpeed, long center, long last,
                                       long dx, long dy) {
        if (initialSpeed * finalSpeed >= 0) {
            return false;
        }
        long room = initialSpeed > 0 ? last - center : center;
        return square(dx).add(square(dy)).compareTo(square(room)) > 0;
    }

    /** 基座–基座仅禁止互换端点或线段相交（不含单端首尾相接的顺轨接力）。 */
    static boolean basesCollide(Path a, Path b) {
        if (a.start.equals(b.start) || a.end.equals(b.end)) {
            return true;
        }
        if (a.start.equals(b.end) && a.end.equals(b.start)) {
            return true;
        }
        if (!a.moves() && !b.moves()) {
            return false;
        }
        if (!a.moves()) {
            return strictlyOnSegment(a.start, b.start, b.end);
        }
        if (!b.moves()) {
            return strictlyOnSegment(b.start, a.start, a.end);
        }
        ExactVec ab = ExactVec.between(a.end, a.start);
        ExactVec cd = ExactVec.between(b.end, b.start);
        int s1 = ab.cross(ExactVec.between(b.start, a.start)).signum();
        int s2 = ab.cross(ExactVec.between(b.end, a.start)).signum();
        if (s1 == 0 && s2 == 0) {
            BigInteger len2 = ab.dot(ab);
            BigInteger p0 = ab.dot(ExactVec.between(b.start, a.start));
            BigInteger p1 = ab.dot(ExactVec.between(b.end, a.start));
            return len2.min(p0.max(p1)).compareTo(BigInteger.ZERO.max(p0.min(p1))) > 0;
        }
        int s3 = cd.cross(ExactVec.between(a.start, b.start)).signum();
        int s4 = cd.cross(ExactVec.between(a.end, b.start)).signum();
        if (s1 * s2 < 0 && s3 * s4 < 0) {
            return true;
        }
        return (s1 == 0 && strictlyBetweenCollinear(b.start, a.start, a.end))
                || (s2 == 0 && strictlyBetweenCollinear(b.end, a.start, a.end))
                || (s3 == 0 && strictlyBetweenCollinear(a.start, b.start, b.end))
                || (s4 == 0 && strictlyBetweenCollinear(a.end, b.start, b.end));
    }

    private static boolean strictlyOnSegment(GridPoint p, GridPoint u, GridPoint v) {
        return ExactVec.between(p, u).cross(ExactVec.between(v, u)).signum() == 0
                && strictlyBetweenCollinear(p, u, v);
    }

    private static boolean strictlyBetweenCollinear(GridPoint p, GridPoint u, GridPoint v) {
        return ExactVec.between(p, u).dot(ExactVec.between(p, v)).signum() < 0;
    }

    static boolean collides(Collider first, Collider second) {
        Path a = first.path;
        Path b = second.path;
        int radius = first.radius + second.radius;
        if (a.start.equals(b.start) || a.end.equals(b.end)) {
            return true;
        }
        if ((!a.moves() && !b.moves())
                || (a.turn != 0 && a.turn == b.turn && a.pivot.equals(b.pivot))) {
            return false;
        }
        double contact = radius / (double) RADIUS_SCALE;
        Vec start = Vec.between(a.start, b.start);
        Vec end = Vec.between(a.end, b.end);
        if (a.turn == 0 && b.turn == 0) {
            return !separated(start.x, end.x, contact) && !separated(start.y, end.y, contact)
                    && nearestOnSegment(start, end).length() < contact;
        }
        Displacement firstMotion = Displacement.of(a);
        Displacement secondMotion = Displacement.of(b);
        double acceleration = firstMotion.accelerationBound() + secondMotion.accelerationBound();
        // 整段轨迹也服从弦线误差界；扩展端点包围盒即可排除相距较远的对象。
        double reach = contact + acceleration / 8;
        if (separated(start.x, end.x, reach) || separated(start.y, end.y, reach)) {
            return false;
        }
        if (a.turn == b.turn || !a.moves() || !b.moves()) {
            return circularCollision(a, b, radius);
        }
        // 分别保留两条轨迹的旋向；从较近的端点计算局部位移，避免在端点附近丢失精度。
        Displacement firstReverse = firstMotion.reversed();
        Displacement secondReverse = secondMotion.reversed();
        RelativeMotion motion = t -> t <= 0.5
                ? start.plus(firstMotion.offsetAt(t).minus(secondMotion.offsetAt(t)))
                : end.plus(firstReverse.offsetAt(1 - t).minus(secondReverse.offsetAt(1 - t)));
        return intersects(motion, contact, acceleration, 0, start, 1, end);
    }

    private static boolean separated(double a, double b, double reach) {
        return Math.min(a, b) > reach || Math.max(a, b) < -reach;
    }

    /** 静止与旋转、同向双旋转的相对轨迹仍是四分之一圆。 */
    private static boolean circularCollision(Path a, Path b, int contact) {
        int turn = a.turn != 0 ? a.turn : b.turn;
        GridPoint ca = a.turn != 0 ? a.pivot : a.start;
        GridPoint cb = b.turn != 0 ? b.pivot : b.start;
        ExactVec target = ExactVec.between(cb, ca);
        ExactVec radius = ExactVec.between(a.start, ca).minus(ExactVec.between(b.start, cb));
        if (radius.dot(target).signum() <= 0 || radius.cross(target).signum() * turn <= 0) {
            return false; // 最近方向不在开弧内；端点已检查过。
        }
        BigInteger c2 = target.dot(target).shiftLeft(8);
        BigInteger r2 = radius.dot(radius).shiftLeft(8);
        BigInteger sum = c2.add(r2).subtract(square(contact));
        return sum.signum() < 0 || sum.multiply(sum).compareTo(c2.multiply(r2).shiftLeft(2)) < 0;
    }

    private static boolean intersects(RelativeMotion motion, double contact, double acceleration,
                                      double lo, Vec left, double hi, Vec right) {
        double duration = hi - lo;
        // 同步相对弦线的误差不超过 max|p''| * duration² / 8。
        double deviation = acceleration * duration * duration / 8;
        double chordDistance = nearestOnSegment(left, right).length();
        if (chordDistance - deviation >= contact) {
            return false;
        }
        double mid = (lo + hi) / 2;
        if (mid == lo || mid == hi) {
            return false;
        }
        if (deviation <= DISTANCE_RESOLUTION) {
            return motion.at(Math.fma(duration, nearestProgress(left, right), lo)).length() < contact;
        }
        Vec center = motion.at(mid);
        return center.length() < contact
                || intersects(motion, contact, acceleration, lo, left, mid, center)
                || intersects(motion, contact, acceleration, mid, center, hi, right);
    }

    private static Vec nearestOnSegment(Vec start, Vec end) {
        double t = nearestProgress(start, end);
        return t == 0 ? start : t == 1 ? end : start.plusScaled(end.minus(start), t);
    }

    private static double nearestProgress(Vec start, Vec end) {
        Vec delta = end.minus(start);
        double lengthSquared = delta.dot(delta);
        return lengthSquared == 0 ? 0 : Math.max(0, Math.min(1, -start.dot(delta) / lengthSquared));
    }

    private interface RelativeMotion {
        Vec at(double t);
    }

    private record Displacement(int turn, Vec vector) {
        static Displacement of(Path path) {
            return new Displacement(path.turn, path.turn == 0 ? Vec.between(path.end, path.start)
                    : Vec.between(path.start, path.pivot));
        }

        Vec offsetAt(double t) {
            if (turn == 0) {
                return Vec.ZERO.plusScaled(vector, t);
            }
            double theta = QUARTER * t;
            double halfSine = Math.sin(theta / 2);
            return Vec.ZERO.plusScaled(vector, -2 * halfSine * halfSine)
                    .plusScaled(vector.quarter(turn), Math.sin(theta));
        }

        double accelerationBound() {
            return turn == 0 ? 0 : vector.length() * QUARTER * QUARTER;
        }

        Displacement reversed() {
            return turn == 0 ? new Displacement(0, Vec.ZERO.minus(vector))
                    : new Displacement(-turn, vector.quarter(turn));
        }
    }

    private record Vec(double x, double y) {
        static final Vec ZERO = new Vec(0, 0);

        static Vec between(GridPoint a, GridPoint b) {
            return new Vec(difference(a.x(), b.x()), difference(a.y(), b.y()));
        }

        private static double difference(long a, long b) {
            long diff = a - b;
            return ((a ^ b) & (a ^ diff)) < 0 ? (double) a - (double) b : diff;
        }

        Vec plus(Vec other) {
            return new Vec(x + other.x, y + other.y);
        }

        Vec minus(Vec other) {
            return new Vec(x - other.x, y - other.y);
        }

        Vec plusScaled(Vec other, double scale) {
            return new Vec(Math.fma(other.x, scale, x), Math.fma(other.y, scale, y));
        }

        Vec quarter(int turn) {
            return new Vec(-turn * y, turn * x);
        }

        double dot(Vec other) {
            return x * other.x + y * other.y;
        }

        double length() {
            return Math.hypot(x, y);
        }
    }

    private record ExactVec(BigInteger x, BigInteger y) {
        static ExactVec between(GridPoint a, GridPoint b) {
            return new ExactVec(BigInteger.valueOf(a.x()).subtract(BigInteger.valueOf(b.x())),
                    BigInteger.valueOf(a.y()).subtract(BigInteger.valueOf(b.y())));
        }

        ExactVec minus(ExactVec other) {
            return new ExactVec(x.subtract(other.x), y.subtract(other.y));
        }

        BigInteger dot(ExactVec other) {
            return x.multiply(other.x).add(y.multiply(other.y));
        }

        BigInteger cross(ExactVec other) {
            return x.multiply(other.y).subtract(y.multiply(other.x));
        }
    }

    private static BigInteger square(long value) {
        BigInteger integer = BigInteger.valueOf(value);
        return integer.multiply(integer);
    }
}
