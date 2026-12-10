package com.starlightarmada.physics;

import net.minecraft.world.phys.Vec3;

/**
 * Minimal immutable quaternion (x, y, z, w) for rigid-body orientation.
 * Unit-quaternion convention: w = cos(angle/2).
 *
 * <p>Independent implementation written for this project — no third-party
 * physics or math code is used.</p>
 */
public record Quat(double x, double y, double z, double w) {

    public static final Quat IDENTITY = new Quat(0.0D, 0.0D, 0.0D, 1.0D);

    public Quat normalized() {
        double len = Math.sqrt(x * x + y * y + z * z + w * w);
        if (len < 1.0E-9D) {
            return IDENTITY;
        }
        return new Quat(x / len, y / len, z / len, w / len);
    }

    /** Hamilton product this ⊗ o (o is applied first, then this). */
    public Quat mul(Quat o) {
        return new Quat(
                w * o.x + x * o.w + y * o.z - z * o.y,
                w * o.y - x * o.z + y * o.w + z * o.x,
                w * o.z + x * o.y - y * o.x + z * o.w,
                w * o.w - x * o.x - y * o.y - z * o.z);
    }

    public Quat conjugate() {
        return new Quat(-x, -y, -z, w);
    }

    /** Rotate a vector by this quaternion. */
    public Vec3 rotate(Vec3 v) {
        Vec3 u = new Vec3(x, y, z);
        Vec3 t = u.cross(v).scale(2.0D);
        return v.add(t.scale(w)).add(u.cross(t));
    }

    /** Rotate a vector by the inverse of this quaternion. */
    public Vec3 rotateInv(Vec3 v) {
        return conjugate().rotate(v);
    }

    /** Integrate orientation by a world-space angular velocity over one tick. */
    public Quat integrate(Vec3 omega) {
        Quat dq = new Quat(omega.x * 0.5D, omega.y * 0.5D, omega.z * 0.5D, 0.0D).mul(this);
        return new Quat(x + dq.x, y + dq.y, z + dq.z, w + dq.w).normalized();
    }

    /** Normalised linear interpolation — smooth enough for render interpolation. */
    public static Quat nlerp(Quat a, Quat b, double t) {
        double dot = a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w;
        Quat bb = dot < 0.0D ? new Quat(-b.x, -b.y, -b.z, -b.w) : b;
        return new Quat(
                a.x + (bb.x - a.x) * t,
                a.y + (bb.y - a.y) * t,
                a.z + (bb.z - a.z) * t,
                a.w + (bb.w - a.w) * t).normalized();
    }

    /** True when no component is NaN or infinite. */
    public boolean isFinite() {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) && Double.isFinite(w);
    }

    public static Quat fromAxisAngle(Vec3 axis, double radians) {
        Vec3 n = axis.lengthSqr() < 1.0E-12D ? new Vec3(0.0D, 1.0D, 0.0D) : axis.normalize();
        double s = Math.sin(radians * 0.5D);
        return new Quat(n.x * s, n.y * s, n.z * s, Math.cos(radians * 0.5D));
    }

    /** Build a quaternion from orthonormal basis columns (right, up, forward). */
    public static Quat fromBasis(Vec3 right, Vec3 up, Vec3 forward) {
        double m00 = right.x, m01 = up.x, m02 = forward.x;
        double m10 = right.y, m11 = up.y, m12 = forward.y;
        double m20 = right.z, m21 = up.z, m22 = forward.z;
        double trace = m00 + m11 + m22;
        double qx, qy, qz, qw;
        if (trace > 0.0D) {
            double s = Math.sqrt(trace + 1.0D) * 2.0D;
            qw = 0.25D * s;
            qx = (m21 - m12) / s;
            qy = (m02 - m20) / s;
            qz = (m10 - m01) / s;
        } else if (m00 > m11 && m00 > m22) {
            double s = Math.sqrt(1.0D + m00 - m11 - m22) * 2.0D;
            qw = (m21 - m12) / s;
            qx = 0.25D * s;
            qy = (m01 + m10) / s;
            qz = (m02 + m20) / s;
        } else if (m11 > m22) {
            double s = Math.sqrt(1.0D + m11 - m00 - m22) * 2.0D;
            qw = (m02 - m20) / s;
            qx = (m01 + m10) / s;
            qy = 0.25D * s;
            qz = (m12 + m21) / s;
        } else {
            double s = Math.sqrt(1.0D + m22 - m00 - m11) * 2.0D;
            qw = (m10 - m01) / s;
            qx = (m02 + m20) / s;
            qy = (m12 + m21) / s;
            qz = 0.25D * s;
        }
        return new Quat(qx, qy, qz, qw).normalized();
    }

    /**
     * Snap to the nearest axis-aligned cube orientation (one of 24),
     * like a contraption "quickly aligning to the block grid" before
     * disassembly (Create Aeronautics behaviour).
     */
    public Quat snappedToGrid() {
        Vec3 u = snapAxis(rotate(new Vec3(0.0D, 1.0D, 0.0D)));
        Vec3 f = rotate(new Vec3(0.0D, 0.0D, 1.0D));
        Vec3 p = f.subtract(u.scale(f.dot(u)));
        if (p.lengthSqr() < 1.0E-6D) {
            Vec3 alt = rotate(new Vec3(1.0D, 0.0D, 0.0D));
            p = alt.subtract(u.scale(alt.dot(u)));
        }
        if (p.lengthSqr() < 1.0E-6D) {
            return IDENTITY;
        }
        p = p.normalize();
        Vec3 ref = leastAligned(u);
        Vec3 refP = ref.subtract(u.scale(ref.dot(u))).normalize();
        double angle = Math.atan2(refP.cross(p).dot(u), refP.dot(p));
        double snappedAngle = Math.round(angle / (Math.PI * 0.5D)) * (Math.PI * 0.5D);
        Vec3 f2 = fromAxisAngle(u, snappedAngle).rotate(refP);
        Vec3 r = u.cross(f2).normalize();
        return fromBasis(r, u, f2);
    }

    private static Vec3 snapAxis(Vec3 v) {
        double ax = Math.abs(v.x), ay = Math.abs(v.y), az = Math.abs(v.z);
        if (ax >= ay && ax >= az) {
            return new Vec3(Math.signum(v.x), 0.0D, 0.0D);
        }
        if (ay >= az) {
            return new Vec3(0.0D, Math.signum(v.y), 0.0D);
        }
        return new Vec3(0.0D, 0.0D, Math.signum(v.z));
    }

    private static Vec3 leastAligned(Vec3 u) {
        double ax = Math.abs(u.x), ay = Math.abs(u.y), az = Math.abs(u.z);
        if (ax <= ay && ax <= az) {
            return new Vec3(1.0D, 0.0D, 0.0D);
        }
        if (ay <= az) {
            return new Vec3(0.0D, 1.0D, 0.0D);
        }
        return new Vec3(0.0D, 0.0D, 1.0D);
    }
}
