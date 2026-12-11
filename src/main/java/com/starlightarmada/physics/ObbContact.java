package com.starlightarmada.physics;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Rotated-box (OBB) versus axis-aligned block collision using the separating
 * axis theorem — the clean-room equivalent of Sable's voxel-collider contacts
 * (its Rapier solver collides the real rotated hull, not the axis-aligned
 * bounding box). Returns the contact normal, penetration depth and a contact
 * point on the hull so an impulse solver can produce rolling, toppling and
 * resting torques from {@code r x J} exactly like a rigid-body engine.
 */
public final class ObbContact {

    /** One contact: normal points away from the block, toward the body. */
    public record Contact(Vec3 normal, double depth, Vec3 point, double friction, double restitution) {
    }

    private ObbContact() {
    }

    /**
     * Collide a rotated box (center, orientation, half extents) against an
     * axis-aligned box. Returns the contact with the smallest penetration —
     * the natural separation direction — or null when the shapes separate.
     */
    public static Contact collide(Vec3 center, Quat q, Vec3 half, AABB block,
                                  double friction, double restitution) {
        Vec3 bc = new Vec3((block.minX + block.maxX) * 0.5D, (block.minY + block.maxY) * 0.5D,
                (block.minZ + block.maxZ) * 0.5D);
        Vec3 bh = new Vec3((block.maxX - block.minX) * 0.5D, (block.maxY - block.minY) * 0.5D,
                (block.maxZ - block.minZ) * 0.5D);

        // The OBB's oriented axes (rotation matrix columns).
        Vec3 ax = q.rotate(new Vec3(1.0D, 0.0D, 0.0D));
        Vec3 ay = q.rotate(new Vec3(0.0D, 1.0D, 0.0D));
        Vec3 az = q.rotate(new Vec3(0.0D, 0.0D, 1.0D));
        Vec3 t = center.subtract(bc);

        double bestPen = Double.MAX_VALUE;
        Vec3 bestAxis = null;

        // 15 candidate axes: 3 world face axes, 3 OBB face axes, 9 edge crosses.
        Vec3[] axes = new Vec3[15];
        int k = 0;
        axes[k++] = new Vec3(1.0D, 0.0D, 0.0D);
        axes[k++] = new Vec3(0.0D, 1.0D, 0.0D);
        axes[k++] = new Vec3(0.0D, 0.0D, 1.0D);
        axes[k++] = ax;
        axes[k++] = ay;
        axes[k++] = az;
        Vec3[] obbAxes = {ax, ay, az};
        Vec3[] worldAxes = {axes[0], axes[1], axes[2]};
        for (Vec3 a : obbAxes) {
            for (Vec3 b : worldAxes) {
                Vec3 cross = a.cross(b);
                if (cross.lengthSqr() > 1.0E-10D) {
                    axes[k++] = cross.normalize();
                }
            }
        }

        for (int i = 0; i < k; i++) {
            Vec3 l = axes[i];
            double len = l.length();
            if (len < 1.0E-8D) {
                continue;
            }
            l = l.scale(1.0D / len);
            double rObb = half.x * Math.abs(l.dot(ax)) + half.y * Math.abs(l.dot(ay)) + half.z * Math.abs(l.dot(az));
            double rBlk = bh.x * Math.abs(l.x) + bh.y * Math.abs(l.y) + bh.z * Math.abs(l.z);
            double dist = Math.abs(t.dot(l));
            double pen = rObb + rBlk - dist;
            if (pen < 0.0D) {
                return null; // separating axis found
            }
            if (pen < bestPen) {
                bestPen = pen;
                bestAxis = l;
            }
        }
        if (bestAxis == null) {
            return null;
        }

        // Orient the normal away from the block (block center -> body center).
        Vec3 normal = t.dot(bestAxis) >= 0.0D ? bestAxis : bestAxis.scale(-1.0D);

        // Contact point: the hull's support point deepest along -normal.
        Vec3 local = q.rotateInv(normal.scale(-1.0D));
        Vec3 cornerLocal = new Vec3(
                Math.signum(local.x) * half.x,
                Math.signum(local.y) * half.y,
                Math.signum(local.z) * half.z);
        Vec3 point = center.add(q.rotate(cornerLocal));

        return new Contact(normal, bestPen, point, friction, restitution);
    }
}
