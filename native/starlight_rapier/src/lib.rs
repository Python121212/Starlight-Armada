//! Thin JNI glue exposing the Rapier rigid-body engine (Apache-2.0) to Java.
//!
//! This is an independent clean-room binding written for Starlight-Armada:
//! it wraps `rapier3d-f64` only. No code from any other Minecraft mod is
//! used. All quantities cross the boundary as doubles; the Java side owns
//! unit conventions (blocks, seconds).
//!
//! Convention notes:
//! * pose arrays are `[x, y, z, qx, qy, qz, qw]` (position + unit quaternion).
//! * inertia arrays are row-major 3x3: `[Ixx, Ixy, Ixz, Iyx, Iyy, Iyz, Izx, Izy, Izz]`.
//! * body id `0` is reserved for "no body"; collider handles with body id `0`
//!   become standalone static colliders (terrain).

use std::collections::HashMap;

use jni::objects::{JClass, JDoubleArray};
use jni::sys::{jboolean, jdouble, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use rapier3d_f64::prelude::*;

struct BodyRec {
    rb: RigidBodyHandle,
    /// Our collider ids (the ones in `World::colliders`) for body-owned boxes.
    colliders: Vec<jlong>,
}

struct World {
    world: PhysicsWorld,
    next: jlong,
    bodies: HashMap<jlong, BodyRec>,
    colliders: HashMap<jlong, ColliderHandle>,
}

impl World {
    fn new() -> Self {
        let mut world = PhysicsWorld::new();
        // Default world settings: Minecraft-style gravity in blocks/s^2 and
        // one simulation step per game tick (dt = 1/20 s). Java overrides
        // both through nativeConfigure.
        world.gravity = Vector::new(0.0, -18.0, 0.0);
        world.integration_parameters.dt = 0.05;
        world.integration_parameters.num_solver_iterations = 4;
        Self {
            world,
            next: 1,
            bodies: HashMap::new(),
            colliders: HashMap::new(),
        }
    }
}

fn w(ptr: jlong) -> &'static mut World {
    unsafe { &mut *(ptr as *mut World) }
}

fn read<const N: usize>(env: &mut JNIEnv, arr: &JDoubleArray) -> [f64; N] {
    let mut buf = [0.0; N];
    let _ = env.get_double_array_region(arr, 0, &mut buf);
    buf
}

fn write_arr(env: &mut JNIEnv, arr: &JDoubleArray, buf: &[f64]) {
    let _ = env.set_double_array_region(arr, 0, buf);
}

fn pose_from(a: &[f64]) -> Pose {
    Pose {
        translation: Vector::new(a[0], a[1], a[2]),
        rotation: Rotation::from_xyzw(a[3], a[4], a[5], a[6]),
    }
}

fn mprops(mass: f64, com: &[f64], inertia: &[f64]) -> MassProperties {
    // Row-major 3x3 -> glam columns (Mat3 is the f64 DMat3 alias).
    let m = Mat3::from_cols(
        Vector::new(inertia[0], inertia[3], inertia[6]),
        Vector::new(inertia[1], inertia[4], inertia[7]),
        Vector::new(inertia[2], inertia[5], inertia[8]),
    );
    MassProperties::with_inertia_matrix(Vector::new(com[0], com[1], com[2]), mass, m)
}

fn wake_flag(b: jboolean) -> bool {
    b != JNI_FALSE
}

// ----------------------------------------------------------------------
// World
// ----------------------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeCreateWorld(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    Box::into_raw(Box::new(World::new())) as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeDestroyWorld(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) {
    if ptr != 0 {
        unsafe {
            drop(Box::from_raw(ptr as *mut World));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeConfigure(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    dt: jdouble,
    solver_iterations: jint,
) {
    let w = w(ptr);
    w.world.integration_parameters.dt = dt;
    w.world.integration_parameters.num_solver_iterations = solver_iterations.max(1) as usize;
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeSetGravity(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    x: jdouble,
    y: jdouble,
    z: jdouble,
) {
    w(ptr).world.gravity = Vector::new(x, y, z);
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeStep(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) {
    w(ptr).world.step();
}

// ----------------------------------------------------------------------
// Bodies
// ----------------------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeAddBody<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    ptr: jlong,
    pose: JDoubleArray<'local>,
    linvel: JDoubleArray<'local>,
    angvel: JDoubleArray<'local>,
    mass: jdouble,
    com: JDoubleArray<'local>,
    inertia: JDoubleArray<'local>,
    lin_damp: jdouble,
    ang_damp: jdouble,
    can_sleep: jboolean,
) -> jlong {
    let w = w(ptr);
    let p: [f64; 7] = read(&mut env, &pose);
    let lv: [f64; 3] = read(&mut env, &linvel);
    let av: [f64; 3] = read(&mut env, &angvel);
    let c: [f64; 3] = read(&mut env, &com);
    let i: [f64; 9] = read(&mut env, &inertia);

    let props = mprops(mass, &c, &i);
    let body = RigidBodyBuilder::dynamic()
        .position(pose_from(&p))
        .linvel(Vector::new(lv[0], lv[1], lv[2]))
        .angvel(Vector::new(av[0], av[1], av[2]))
        .additional_mass_properties(props)
        .linear_damping(lin_damp)
        .angular_damping(ang_damp)
        .can_sleep(wake_flag(can_sleep));
    let rb = w.world.bodies.insert(body);
    let id = w.next;
    w.next += 1;
    w.bodies.insert(id, BodyRec { rb, colliders: Vec::new() });
    id
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeRemoveBody(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    id: jlong,
) {
    let w = w(ptr);
    if let Some(rec) = w.bodies.remove(&id) {
        for c in &rec.colliders {
            w.colliders.remove(c);
        }
        w.world.remove_body(rec.rb);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeSetPose<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    ptr: jlong,
    id: jlong,
    pose: JDoubleArray<'local>,
    wake: jboolean,
) {
    let p: [f64; 7] = read(&mut env, &pose);
    let w = w(ptr);
    if let Some(rec) = w.bodies.get(&id) {
        if let Some(rb) = w.world.bodies.get_mut(rec.rb) {
            rb.set_position(pose_from(&p), wake_flag(wake));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeGetPose<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    ptr: jlong,
    id: jlong,
    out: JDoubleArray<'local>,
) {
    let w = w(ptr);
    let mut buf = [0.0; 7];
    if let Some(rec) = w.bodies.get(&id) {
        if let Some(rb) = w.world.bodies.get(rec.rb) {
            let t = rb.translation();
            let r = rb.rotation();
            buf = [t.x, t.y, t.z, r.x, r.y, r.z, r.w];
        }
    }
    write_arr(&mut env, &out, &buf);
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeSetVel<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    ptr: jlong,
    id: jlong,
    lin: JDoubleArray<'local>,
    ang: JDoubleArray<'local>,
    wake: jboolean,
) {
    let lv: [f64; 3] = read(&mut env, &lin);
    let av: [f64; 3] = read(&mut env, &ang);
    let w = w(ptr);
    if let Some(rec) = w.bodies.get(&id) {
        if let Some(rb) = w.world.bodies.get_mut(rec.rb) {
            rb.set_linvel(Vector::new(lv[0], lv[1], lv[2]), wake_flag(wake));
            rb.set_angvel(Vector::new(av[0], av[1], av[2]), wake_flag(wake));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeGetVel<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    ptr: jlong,
    id: jlong,
    out_lin: JDoubleArray<'local>,
    out_ang: JDoubleArray<'local>,
) {
    let w = w(ptr);
    let mut lv = [0.0; 3];
    let mut av = [0.0; 3];
    if let Some(rec) = w.bodies.get(&id) {
        if let Some(rb) = w.world.bodies.get(rec.rb) {
            let l = rb.linvel();
            let a = rb.angvel();
            lv = [l.x, l.y, l.z];
            av = [a.x, a.y, a.z];
        }
    }
    write_arr(&mut env, &out_lin, &lv);
    write_arr(&mut env, &out_ang, &av);
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeApplyImpulse<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    ptr: jlong,
    id: jlong,
    imp: JDoubleArray<'local>,
    wake: jboolean,
) {
    let v: [f64; 3] = read(&mut env, &imp);
    let w = w(ptr);
    if let Some(rec) = w.bodies.get(&id) {
        if let Some(rb) = w.world.bodies.get_mut(rec.rb) {
            rb.apply_impulse(Vector::new(v[0], v[1], v[2]), wake_flag(wake));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeApplyImpulseAtPoint<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    ptr: jlong,
    id: jlong,
    imp: JDoubleArray<'local>,
    point: JDoubleArray<'local>,
    wake: jboolean,
) {
    let v: [f64; 3] = read(&mut env, &imp);
    let p: [f64; 3] = read(&mut env, &point);
    let w = w(ptr);
    if let Some(rec) = w.bodies.get(&id) {
        if let Some(rb) = w.world.bodies.get_mut(rec.rb) {
            rb.apply_impulse_at_point(
                Vector::new(v[0], v[1], v[2]),
                Vector::new(p[0], p[1], p[2]),
                wake_flag(wake),
            );
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeApplyTorqueImpulse<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    ptr: jlong,
    id: jlong,
    tor: JDoubleArray<'local>,
    wake: jboolean,
) {
    let v: [f64; 3] = read(&mut env, &tor);
    let w = w(ptr);
    if let Some(rec) = w.bodies.get(&id) {
        if let Some(rb) = w.world.bodies.get_mut(rec.rb) {
            rb.apply_torque_impulse(Vector::new(v[0], v[1], v[2]), wake_flag(wake));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeWake(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    id: jlong,
) {
    let w = w(ptr);
    if let Some(rec) = w.bodies.get(&id) {
        if let Some(rb) = w.world.bodies.get_mut(rec.rb) {
            rb.wake_up(true);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeIsSleeping(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    id: jlong,
) -> jboolean {
    let w = w(ptr);
    if let Some(rec) = w.bodies.get(&id) {
        if let Some(rb) = w.world.bodies.get(rec.rb) {
            return if rb.is_sleeping() { JNI_TRUE } else { JNI_FALSE };
        }
    }
    JNI_FALSE
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeSetDamping(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    id: jlong,
    lin: jdouble,
    ang: jdouble,
) {
    let w = w(ptr);
    if let Some(rec) = w.bodies.get(&id) {
        if let Some(rb) = w.world.bodies.get_mut(rec.rb) {
            rb.set_linear_damping(lin);
            rb.set_angular_damping(ang);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeSetMassProps<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    ptr: jlong,
    id: jlong,
    mass: jdouble,
    com: JDoubleArray<'local>,
    inertia: JDoubleArray<'local>,
    wake: jboolean,
) {
    let c: [f64; 3] = read(&mut env, &com);
    let i: [f64; 9] = read(&mut env, &inertia);
    let props = mprops(mass, &c, &i);
    let w = w(ptr);
    if let Some(rec) = w.bodies.get(&id) {
        if let Some(rb) = w.world.bodies.get_mut(rec.rb) {
            rb.set_additional_mass_properties(props, wake_flag(wake));
        }
    }
}

// ----------------------------------------------------------------------
// Colliders
// ----------------------------------------------------------------------

/// Adds a box collider. With `body_id != 0` the box is attached to that body
/// (offset relative to the body frame, massless — the body's mass properties
/// carry the mass). With `body_id == 0` the box is a static terrain collider
/// and `offset` is its world-space center.
#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeAddBox<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    ptr: jlong,
    body_id: jlong,
    half: JDoubleArray<'local>,
    offset: JDoubleArray<'local>,
    friction: jdouble,
    restitution: jdouble,
) -> jlong {
    let h: [f64; 3] = read(&mut env, &half);
    let o: [f64; 3] = read(&mut env, &offset);
    let w = w(ptr);
    // Massless shape: the body's MassProperties carry all mass, so the
    // collider must not add its own density-derived mass on top.
    let builder = ColliderBuilder::cuboid(h[0], h[1], h[2])
        .translation(Vector::new(o[0], o[1], o[2]))
        .friction(friction)
        .restitution(restitution)
        .mass(0.0);
    let handle = if body_id != 0 {
        match w.bodies.get(&body_id) {
            Some(rec) => {
                let rb = rec.rb;
                w.world
                    .colliders
                    .insert_with_parent(builder, rb, &mut w.world.bodies)
            }
            None => return 0,
        }
    } else {
        w.world.colliders.insert(builder)
    };
    let id = w.next;
    w.next += 1;
    w.colliders.insert(id, handle);
    if body_id != 0 {
        if let Some(rec) = w.bodies.get_mut(&body_id) {
            rec.colliders.push(id);
        }
    }
    id
}

#[no_mangle]
pub extern "system" fn Java_com_starlightarmada_physics_RapierNative_nativeRemoveCollider(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    id: jlong,
) {
    let w = w(ptr);
    if let Some(handle) = w.colliders.remove(&id) {
        w.world.remove_collider(handle);
    }
}
