package com.starlightarmada.physics;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.GsonHelper;
import net.minecraft.util.profiling.ProfilerFiller;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Loads {@code data/&lt;namespace&gt;/physics_properties/*.json} datapack
 * overrides for {@link BlockPhysicsProperties} (same data-driven idea as the
 * official Create Aeronautics / Sable setup, our own schema).
 *
 * <p>Schema (each file one override):</p>
 * <pre>{@code
 * {
 *   "selector": "minecraft:ice",   // block id, or "#namespace:tag"
 *   "priority": 100,               // optional, higher priority wins
 *   "mass": 0.9,
 *   "friction": 0.02,
 *   "restitution": 0.2
 * }
 * }</pre>
 * All properties are optional; a nested {@code "properties"} object is also
 * accepted (keys with or without a {@code "starlightarmada:"} prefix).
 */
public class PhysicsPropertiesLoader extends SimpleJsonResourceReloadListener {

    private static final Gson GSON = new Gson();

    public PhysicsPropertiesLoader() {
        super(GSON, "physics_properties");
    }

    @Override
    protected void apply(Map<ResourceLocation, JsonElement> objects, ResourceManager resourceManager, ProfilerFiller profiler) {
        List<BlockPhysicsProperties.Override> loaded = new ArrayList<>();
        for (Map.Entry<ResourceLocation, JsonElement> entry : objects.entrySet()) {
            try {
                if (!entry.getValue().isJsonObject()) {
                    continue;
                }
                JsonObject root = entry.getValue().getAsJsonObject();
                String selector = GsonHelper.getAsString(root, "selector", "*");
                boolean tag = selector.startsWith("#");
                String target = tag ? selector.substring(1) : selector;
                if (target.equals("*")) {
                    continue; // wildcard not supported yet
                }
                int priority = GsonHelper.getAsInt(root, "priority", 0);

                JsonObject props = root.has("properties") && root.get("properties").isJsonObject()
                        ? root.getAsJsonObject("properties") : root;

                Double mass = read(props, "mass");
                Double friction = read(props, "friction");
                Double restitution = read(props, "restitution");

                loaded.add(new BlockPhysicsProperties.Override(
                        priority, tag, new ResourceLocation(target), mass, friction, restitution));
            } catch (Exception ignored) {
                // malformed files are skipped rather than crashing the reload
            }
        }
        BlockPhysicsProperties.applyOverrides(loaded);
    }

    private static Double read(JsonObject props, String key) {
        if (props.has(key) && props.get(key).isJsonPrimitive()) {
            return props.get(key).getAsDouble();
        }
        String prefixed = "starlightarmada:" + key;
        if (props.has(prefixed) && props.get(prefixed).isJsonPrimitive()) {
            return props.get(prefixed).getAsDouble();
        }
        return null;
    }
}
