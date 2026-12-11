package com.starlightarmada.physics;

import net.minecraft.world.phys.Vec3;

/**
 * Minimal 3×3 matrix for rigid-body inertia tensors.
 *
 * <p>Convention: {@code transform(v)} computes M·v with v a column vector,
 * and {@code fromQuat(q)} matches {@link Quat#rotate(Vec3)} exactly, so
 * {@code Mat3.fromQuat(q).transform(v).equals(q.rotate(v))}. Independent
 * implementation (clean-room) — the full inertia-tensor idea mirrors the
 * mass-properties model of Sable's physics (per-block box inertia summed
 * with the parallel-axis theorem), no code copied.</p>
 */
public record Mat3(
        double m00, double m01, double m02,
        double m10, double m11, double m12,
        double m20, double m21, double m22) {

    public static final Mat3 ZERO = new Mat3(0, 0, 0, 0, 0, 0, 0, 0, 0);
    public static final Mat3 IDENTITY = new Mat3(1, 0, 0, 0, 1, 0, 0, 0, 1);

    public static Mat3 diagonal(double d) {
        return new Mat3(d, 0, 0, 0, d, 0, 0, 0, d);
    }

    /** M·v */
    public Vec3 transform(Vec3 v) {
        return new Vec3(
                m00 * v.x + m01 * v.y + m02 * v.z,
                m10 * v.x + m11 * v.y + m12 * v.z,
                m20 * v.x + m21 * v.y + m22 * v.z);
    }

    public Mat3 add(Mat3 o) {
        return new Mat3(
                m00 + o.m00, m01 + o.m01, m02 + o.m02,
                m10 + o.m10, m11 + o.m11, m12 + o.m12,
                m20 + o.m20, m21 + o.m21, m22 + o.m22);
    }

    public Mat3 scale(double s) {
        return new Mat3(
                m00 * s, m01 * s, m02 * s,
                m10 * s, m11 * s, m12 * s,
                m20 * s, m21 * s, m22 * s);
    }

    /** this · o */
    public Mat3 mul(Mat3 o) {
        return new Mat3(
                m00 * o.m00 + m01 * o.m10 + m02 * o.m20,
                m00 * o.m01 + m01 * o.m11 + m02 * o.m21,
                m00 * o.m02 + m01 * o.m12 + m02 * o.m22,
                m10 * o.m00 + m11 * o.m10 + m12 * o.m20,
                m10 * o.m01 + m11 * o.m11 + m12 * o.m21,
                m10 * o.m02 + m11 * o.m12 + m12 * o.m22,
                m20 * o.m00 + m21 * o.m10 + m22 * o.m20,
                m20 * o.m01 + m21 * o.m11 + m22 * o.m21,
                m20 * o.m02 + m21 * o.m12 + m22 * o.m22);
    }

    public Mat3 transposed() {
        return new Mat3(
                m00, m10, m20,
                m01, m11, m21,
                m02, m12, m22);
    }

    /** Inverse via adjugate. Caller guarantees a non-singular matrix. */
    public Mat3 inverted() {
        double c00 = m11 * m22 - m12 * m21;
        double c01 = m02 * m21 - m01 * m22;
        double c02 = m01 * m12 - m02 * m11;
        double det = m00 * c00 + m01 * (m12 * m20 - m10 * m22) + m02 * (m10 * m21 - m11 * m20);
        if (Math.abs(det) < 1.0E-12D) {
            // Degenerate inertia: fall back to a large isotropic value so the
            // body simply resists spin instead of exploding.
            return diagonal(1.0E6D);
        }
        double inv = 1.0D / det;
        return new Mat3(
                c00 * inv, c01 * inv, c02 * inv,
                (m12 * m20 - m10 * m22) * inv, (m00 * m22 - m02 * m20) * inv, (m02 * m10 - m00 * m12) * inv,
                (m10 * m21 - m11 * m20) * inv, (m01 * m20 - m00 * m21) * inv, (m00 * m11 - m01 * m10) * inv);
    }

    /** Outer product a·bᵀ. */
    public static Mat3 outer(Vec3 a, Vec3 b) {
        return new Mat3(
                a.x * b.x, a.x * b.y, a.x * b.z,
                a.y * b.x, a.y * b.y, a.y * b.z,
                a.z * b.x, a.z * b.y, a.z * b.z);
    }

    /** Rotation matrix of unit quaternion q — matches {@link Quat#rotate(Vec3)}. */
    public static Mat3 fromQuat(Quat q) {
        double x = q.x(), y = q.y(), z = q.z(), w = q.w();
        double xx = x * x, yy = y * y, zz = z * z;
        double xy = x * y, xz = x * z, yz = y * z;
        double wx = w * x, wy = w * y, wz = w * z;
        return new Mat3(
                1.0D - 2.0D * (yy + zz), 2.0D * (xy - wz), 2.0D * (xz + wy),
                2.0D * (xy + wz), 1.0D - 2.0D * (xx + zz), 2.0D * (yz - wx),
                2.0D * (xz - wy), 2.0D * (yz + wx), 1.0D - 2.0D * (xx + yy));
    }

    /** R·M·Rᵀ — this tensor re-expressed in the frame rotated by q. */
    public Mat3 rotatedBy(Quat q) {
        Mat3 r = fromQuat(q);
        return r.mul(this).mul(r.transposed());
    }

    public double trace() {
        return m00 + m11 + m22;
    }
}
