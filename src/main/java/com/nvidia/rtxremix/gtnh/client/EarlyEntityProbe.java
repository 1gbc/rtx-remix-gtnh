package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizons.angelica.rendering.celeritas.CeleritasWorldRenderer;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.EntitySurface;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.gtnh.mixin.AbstractTextureAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ModelChest;
import net.minecraft.client.model.ModelCow;
import net.minecraft.client.model.ModelPig;
import net.minecraft.client.model.ModelQuadruped;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.entity.passive.EntityAnimal;
import net.minecraft.entity.passive.EntityCow;
import net.minecraft.entity.passive.EntityPig;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityEnderChest;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.util.ArrayList;
import java.util.IdentityHashMap;

/** Predict current poses, but learn ownership only from a matching ordinary Angelica draw. */
final class EarlyEntityProbe {
    private static final float SCALE = 1f / 16;
    private static final float EPSILON = 0.001f;
    private static final int LIMIT = 128;

    private static final class Batch {
        final ResourceLocation texture;
        final VerifiedEntityLayer layer = new VerifiedEntityLayer();
        final ModelQuadruped model;
        final ModelRenderer[] parts;
        int count, armed, id;

        Batch(String path, ModelQuadruped model) {
            texture = new ResourceLocation("textures/entity/" + path + ".png");
            this.model = model;
            parts = model == null ? null : new ModelRenderer[] {
                    model.head, model.body, model.leg1, model.leg2, model.leg3, model.leg4};
        }
    }

    private static final class Entry {
        final Matrix4f root = new Matrix4f();
        final Matrix4f[] poses = new Matrix4f[6];
        final CapturedEntityGeometry[] meshes = new CapturedEntityGeometry[6];
        Batch batch;
        int draws, matches;
        boolean material, armed;
        float lid;
        Entry() {
            for (int i = 0; i < poses.length; i++) poses[i] = new Matrix4f();
        }
    }

    private final Batch pigs = new Batch("pig/pig", new ModelPig());
    private final Batch cows = new Batch("cow/cow", new ModelCow());
    private final Batch normal = new Batch("chest/normal", null);
    private final Batch trapped = new Batch("chest/trapped", null);
    private final Batch ender = new Batch("chest/ender", null);
    private final Batch[] batches = {pigs, cows, normal, trapped, ender};
    private final ModelChest box = new ModelChest();
    private final ArrayList<Entry> pool = new ArrayList<>();
    private final IdentityHashMap<Object, Entry> owners = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Batch> verified = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Boolean> listed = new IdentityHashMap<>();
    private final BasicMachinePass machines = RemixClient.booleanProperty("rtxremix.gtnh.pass0BasicMachines", true)
            ? new BasicMachinePass() : null;
    private boolean machineScene, complete;
    private int animals, boxes, frames, dispatched, unresolved;
    private final Samples animalSamples = new Samples(), chestSamples = new Samples();

    boolean separateAnimal(Object owner) {
        var e = owners.get(owner);
        return e != null && e.batch.model != null;
    }

    void arm(Object owner) {
        var e = owners.get(owner);
        if (e != null && !e.armed) {
            e.armed = true;
            if (++e.batch.armed == e.batch.count) e.batch.layer.arm();
        }
    }

    VerifiedEntityLayer layerFor(ResourceLocation name, Object layer, boolean staged) {
        for (Batch b : batches) {
            if (b.count == 0 || !b.texture.equals(name)) continue;
            if (!staged) b.layer.observe(layer);
            return b.layer;
        }
        return null;
    }

    static final class Samples {
        int visible, culled, unexpected, missing, mismatch, cold, material, matched;

        void record(boolean expected, int callbacks, boolean geometry, boolean ready, boolean surface) {
            if (!expected) {
                culled++;
                if (callbacks > 0) unexpected++;
                return;
            }
            visible++;
            if (callbacks == 0) missing++;
            else if (!geometry) mismatch++;
            else if (!ready) cold++;
            else if (!surface) material++;
            else matched++;
        }

        @Override
        public String toString() {
            return matched + "/" + visible + " missing=" + missing + " geometry=" + mismatch + " cold=" + cold
                    + " material=" + material + " culled=" + culled + " unexpected=" + unexpected;
        }
    }

    // AbstractTexture.getGlTextureId can allocate a GL name. Never warm a texture from the probe.
    private static int texture(ResourceLocation name) {
        var texture = Minecraft.getMinecraft().getTextureManager().getTexture(name);
        return texture instanceof AbstractTextureAccessor access ? access.remixGtnh$textureId() : -1;
    }

    private static boolean inView(CeleritasWorldRenderer renderer, AxisAlignedBB box) {
        var viewport = renderer.getLastViewport();
        return viewport != null && box != null && viewport.isBoxVisible(
                box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
    }

    void dispatched(Object tile) { if (owners.containsKey(tile)) dispatched++; }
    void unresolved(Object tile) { if (owners.containsKey(tile)) unresolved++; }

    void reset() {
        owners.clear();
        listed.clear();
        complete = machineScene = false;
        animals = boxes = 0;
        for (Batch b : batches) {
            b.count = b.armed = 0;
            b.layer.beginFrame();
        }
    }

    private Entry add(Object owner, Batch b) {
        int index = owners.size();
        if (index == pool.size()) pool.add(new Entry());
        Entry e = pool.get(index);
        e.batch = b;
        e.material = true;
        e.armed = false;
        e.draws = e.matches = 0;
        if (b.count++ == 0) {
            int id = texture(b.texture);
            if (id != b.id) b.layer.approve(false);
            b.id = id;
        }
        owners.put(owner, e);
        return e;
    }

    void capture(World world, Object viewer, SceneCamera camera, float tick, WorldEntityCapture cache) {
        var renderer = CeleritasWorldRenderer.getInstanceOrNull();
        if (renderer == null || world.loadedEntityList.size() - 1 > LIMIT || world.loadedTileEntityList.size() > LIMIT) return;
        for (Object owner : world.loadedEntityList) {
            if (owner == viewer) continue;
            Batch batch;
            if (owner.getClass() == EntityPig.class && !((EntityPig) owner).getSaddled()) batch = pigs;
            else if (owner.getClass() == EntityCow.class) batch = cows;
            else return;
            EntityAnimal p = (EntityAnimal) owner;
            if (p.isChild() || p.isRiding() || p.riddenByEntity != null || p.isInvisible() || p.isDead
                    || p.deathTime != 0 || p.hasCustomNameTag() || p.hurtTime != 0 || p.isBurning()
                    || !p.getActivePotionEffects().isEmpty() || p.ticksExisted == 0 || p.worldObj != world
                    || !p.isInRangeToRender3d(camera.renderX(), camera.renderY(), camera.renderZ())
                    || !renderer.isEntityVisible(p) || (!p.ignoreFrustumCheck && !inView(renderer, p.boundingBox))) return;
            Entry e = add(owner, batch);
            animals++;
            var model = batch.model;
            var parts = batch.parts;
            float body = yaw(p.prevRenderYawOffset, p.renderYawOffset, tick);
            float head = yaw(p.prevRotationYawHead, p.rotationYawHead, tick);
            float swing = p.limbSwing - p.limbSwingAmount * (1 - tick);
            float amount = p.prevLimbSwingAmount + (p.limbSwingAmount - p.prevLimbSwingAmount) * tick;
            float pitch = p.prevRotationPitch + (p.rotationPitch - p.prevRotationPitch) * tick;
            model.setRotationAngles(swing, Math.min(1, amount), p.ticksExisted + tick, head - body, pitch, SCALE, p);
            var root = e.root.translation(
                    (float) (p.lastTickPosX + (p.posX - p.lastTickPosX) * tick - camera.originX()),
                    (float) (p.lastTickPosY + (p.posY - p.lastTickPosY) * tick),
                    (float) (p.lastTickPosZ + (p.posZ - p.lastTickPosZ) * tick - camera.originZ()))
                    .rotateY((float) Math.toRadians(180 - body)).scale(-1, -1, 1).translate(0, -1.5078125f, 0);
            for (int i = 0; i < parts.length; i++) {
                var part = parts[i];
                e.meshes[i] = cache.modelGeometry(part, SCALE);
                e.poses[i].set(root).translate(part.rotationPointX * SCALE, part.rotationPointY * SCALE,
                        part.rotationPointZ * SCALE).rotateZYX(part.rotateAngleZ, part.rotateAngleY, part.rotateAngleX);
            }
        }
        if (!world.loadedTileEntityList.isEmpty()) {
            var tiles = renderer.blockEntityIterator();
            while (tiles.hasNext()) listed.put(tiles.next(), true);
        }
        for (Object owner : world.loadedTileEntityList) {
            Batch batch;
            float lid;
            if (owner.getClass() == TileEntityChest.class) {
                TileEntityChest c = (TileEntityChest) owner;
                if (!c.adjacentChestChecked || c.adjacentChestXNeg != null || c.adjacentChestXPos != null
                        || c.adjacentChestZNeg != null || c.adjacentChestZPos != null) return;
                if (c.getBlockType() == Blocks.chest) batch = normal;
                else if (c.getBlockType() == Blocks.trapped_chest) batch = trapped;
                else return;
                lid = lidRotation(c.prevLidAngle, c.lidAngle, tick);
            } else if (owner.getClass() == TileEntityEnderChest.class) {
                TileEntityEnderChest c = (TileEntityEnderChest) owner;
                if (c.getBlockType() != Blocks.ender_chest) return;
                batch = ender;
                lid = lidRotation(c.field_145975_i, c.field_145972_a, tick);
            } else {
                if (machines == null || !machines.terrainOnly(world, owner)) return;
                machineScene = true;
                continue;
            }
            TileEntity c = (TileEntity) owner;
            if (c.isInvalid() || c.getWorldObj() != world || world.getTileEntity(c.xCoord, c.yCoord, c.zCoord) != c
                    || !listed.containsKey(c) || !inView(renderer, c.getRenderBoundingBox())
                    || c.getDistanceFrom(camera.renderX(), camera.renderY(), camera.renderZ()) >= c.getMaxRenderDistanceSquared()) return;
            Entry e = add(c, batch);
            boxes++;
            e.lid = lid;
            int facing = c.getBlockMetadata();
            if (facing < 2 || facing > 5) return;
            int angle = switch (facing) { case 2 -> 180; case 3 -> 0; case 4 -> 90; default -> -90; };
            e.root.translation(c.xCoord - camera.originX() + 0.5f, c.yCoord + 0.5f, c.zCoord - camera.originZ() + 0.5f)
                    .scale(1, -1, -1).rotateY((float) Math.toRadians(angle)).translate(-0.5f, -0.5f, -0.5f);
            e.meshes[0] = cache.modelGeometry(box.chestBelow, SCALE);
            e.meshes[1] = cache.modelGeometry(box.chestLid, SCALE);
            e.meshes[2] = cache.modelGeometry(box.chestKnob, SCALE);
        }
        complete = owners.size() == animals + boxes && (machineScene || !owners.isEmpty());
    }

    boolean stage(WorldEntityCapture entities, ChestScene chests, SceneCamera camera) {
        if (!complete || verified.size() != owners.size()) return false;
        for (var item : owners.entrySet()) {
            var b = item.getValue().batch;
            if (verified.get(item.getKey()) != b || !b.layer.ready() || b.id <= 0) return false;
        }
        boolean success = false;
        try {
            for (var item : owners.entrySet()) {
                var owner = item.getKey();
                var e = item.getValue();
                if (e.batch.model != null) {
                    for (int i = 0; i < e.poses.length; i++) {
                        if (e.meshes[i] == null || !entities.captureEarlyPart(owner, e.batch.id, e.meshes[i],
                                e.poses[i], camera)) return false;
                    }
                } else {
                    box.chestLid.rotateAngleX = e.lid;
                    if (!chests.capture((TileEntity) owner, box, e.batch.id, e.root, camera.originX(), camera.originZ())) return false;
                }
            }
            success = true;
            return true;
        } finally {
            if (!success) {
                entities.discardCapture();
                chests.discardCapture();
            }
        }
    }

    boolean machineScene() { return machineScene; }
    boolean published(int entityParts, int chestParts) {
        return completePublication(animals, boxes, entityParts, chestParts);
    }

    static boolean completePublication(int animals, int boxes, int entityParts, int chestParts) {
        return entityParts == animals * 6 && chestParts == boxes * 3;
    }

    boolean owns(Object owner) { return owners.containsKey(owner); }
    void clearLayers() { for (Batch b : batches) b.layer.approve(false); }
    void invalidate() { verified.clear(); }

    static float yaw(float previous, float current, float tick) {
        return previous + MathHelper.wrapAngleTo180_float(current - previous) * tick;
    }

    static float lidRotation(float previous, float current, float tick) {
        float closed = 1 - (previous + (current - previous) * tick);
        return -(1 - closed * closed * closed) * (float) Math.PI / 2;
    }

    void observe(Object owner, Matrix4fc pose, CapturedEntityGeometry geometry, int id, EntitySurface state) {
        Entry e = owners.get(owner);
        if (e == null || e.batch.model == null) return;
        e.draws++;
        e.material &= id == e.batch.id && !state.blended() && state.alphaReference() == 26;
        for (int i = 0; i < e.poses.length; i++) {
            if ((e.matches & (1 << i)) == 0 && geometry.equals(e.meshes[i]) && e.poses[i].equals(pose, EPSILON)) {
                e.matches |= 1 << i;
                return;
            }
        }
    }

    void observeChest(Object owner, Matrix4fc pose, ModelChest actual, WorldEntityCapture cache, int id) {
        Entry e = owners.get(owner);
        if (e == null || e.batch.model != null) return;
        e.draws++;
        e.material &= id == e.batch.id;
        if (e.root.equals(pose, EPSILON) && Math.abs(actual.chestLid.rotateAngleX - e.lid) <= EPSILON
                && e.meshes[0] != null && e.meshes[0].equals(cache.modelGeometry(actual.chestBelow, SCALE))
                && e.meshes[1] != null && e.meshes[1].equals(cache.modelGeometry(actual.chestLid, SCALE))
                && e.meshes[2] != null && e.meshes[2].equals(cache.modelGeometry(actual.chestKnob, SCALE))) e.matches++;
    }

    void finish() {
        invalidate();
        clearLayers();
        if (!complete) {
            reset();
            return;
        }
        boolean valid = true;
        for (var item : owners.entrySet()) {
            Entry e = item.getValue();
            boolean animal = e.batch.model != null;
            boolean exact = animal ? e.draws == 6 && e.matches == 63 : e.draws == 1 && e.matches == 1;
            (animal ? animalSamples : chestSamples).record(true, e.draws, exact, e.batch.id > 0, e.material);
            if (exact && e.material && e.batch.id > 0) verified.put(item.getKey(), e.batch);
            else valid = false;
        }
        for (Batch b : batches) b.layer.approve(valid && b.count != 0);
        if (++frames % 120 == 0) {
            RemixClient.LOG.info("Early pose probe animals={} chests={} dispatched={} unresolved={}",
                    animalSamples, chestSamples, dispatched, unresolved);
        }
        reset();
    }
}
