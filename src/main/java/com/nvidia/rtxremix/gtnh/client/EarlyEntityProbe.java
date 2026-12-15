package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizons.angelica.rendering.celeritas.CeleritasWorldRenderer;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.EntitySurface;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.gtnh.mixin.AbstractTextureAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ModelChest;
import net.minecraft.client.model.ModelPig;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.entity.passive.EntityPig;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.lang.ref.WeakReference;

/** Opt-in Pass 0 capture. Only previously verified vanilla objects can enter the direct experiment. */
final class EarlyEntityProbe {
    private static final float SCALE = 1f / 16;
    private static final float EPSILON = 0.001f;
    private final ModelPig model = new ModelPig();
    private final ModelRenderer[] parts = {model.head, model.body, model.leg1, model.leg2, model.leg3, model.leg4};
    private final Matrix4f[] poses = new Matrix4f[parts.length];
    private final CapturedEntityGeometry[] meshes = new CapturedEntityGeometry[parts.length];
    private final ModelChest box = new ModelChest();
    private CapturedEntityGeometry baseMesh, lidMesh, knobMesh;
    private final Matrix4f chestPose = new Matrix4f();
    private EntityPig pig;
    private TileEntityChest chest;
    private float lid;
    private int matches, draws, chestDraws;
    private boolean chestMatch;
    private final BasicMachinePass machines = RemixClient.booleanProperty("rtxremix.gtnh.pass0BasicMachines", true)
            ? new BasicMachinePass() : null;
    private boolean machineScene;
    private final VerifiedEntityLayer pigLayer = new VerifiedEntityLayer();
    private final VerifiedEntityLayer chestLayer = new VerifiedEntityLayer();

    private WeakReference<EntityPig> verifiedPig = new WeakReference<>(null);
    private WeakReference<TileEntityChest> verifiedChest = new WeakReference<>(null);
    private int verifiedPigTexture, verifiedChestTexture;
    private static final ResourceLocation PIG = new ResourceLocation("textures/entity/pig/pig.png");
    private static final ResourceLocation CHEST = new ResourceLocation("textures/entity/chest/normal.png");
    private final Samples pigs = new Samples(), chests = new Samples();
    private int frames, pigTexture, chestTexture, unlisted, unlistedDraws, dispatched, unresolved;
    private boolean pigVisible, chestVisible, listed, pigMaterial, chestMaterial;

    boolean separatePig(Object owner) {
        return pig != null && pig == owner;
    }

    void arm(Object owner) {
        if (owner == pig) pigLayer.arm();
        if (owner == chest) chestLayer.arm();
    }

    VerifiedEntityLayer layerFor(ResourceLocation name, Object layer, boolean staged) {
        if (pig != null && PIG.equals(name)) {
            if (!staged && draws == parts.length && pigMaterial) pigLayer.observe(layer);
            return pigLayer;
        }
        if (chest != null && CHEST.equals(name)) {
            if (!staged && chestDraws == 1 && chestMaterial) chestLayer.observe(layer);
            return chestLayer;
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

    void dispatched(Object tile) {
        if (tile != null && tile == chest) dispatched++;
    }

    void unresolved(Object tile) {
        if (tile != null && tile == chest) unresolved++;
    }

    EarlyEntityProbe() {
        for (int i = 0; i < poses.length; i++) poses[i] = new Matrix4f();
    }

    void reset() {
        pig = null;
        chest = null;
        matches = draws = chestDraws = 0;
        chestMatch = false;
        pigMaterial = chestMaterial = true;
        listed = false;
        machineScene = false;
        pigLayer.beginFrame();
        chestLayer.beginFrame();
    }

    void capture(World world, SceneCamera camera, float tick, WorldEntityCapture cache) {
        var renderer = CeleritasWorldRenderer.getInstanceOrNull();
        if (renderer == null) return;
        for (Object owner : world.loadedEntityList) {
            if (!(owner instanceof EntityPig p) || p.getClass() != EntityPig.class || p.isChild()
                    || p.getSaddled() || p.isRiding() || p.riddenByEntity != null || p.isInvisible()
                    || p.isDead || p.deathTime != 0 || p.hasCustomNameTag()) continue;
            float body = yaw(p.prevRenderYawOffset, p.renderYawOffset, tick);
            float head = yaw(p.prevRotationYawHead, p.rotationYawHead, tick);
            float swing = p.limbSwing - p.limbSwingAmount * (1 - tick);
            float amount = p.prevLimbSwingAmount + (p.limbSwingAmount - p.prevLimbSwingAmount) * tick;
            float pitch = p.prevRotationPitch + (p.rotationPitch - p.prevRotationPitch) * tick;
            model.setRotationAngles(swing, Math.min(1, amount), p.ticksExisted + tick, head - body, pitch, SCALE, p);
            var root = new Matrix4f().translation(
                    (float) (p.lastTickPosX + (p.posX - p.lastTickPosX) * tick - camera.originX()),
                    (float) (p.lastTickPosY + (p.posY - p.lastTickPosY) * tick),
                    (float) (p.lastTickPosZ + (p.posZ - p.lastTickPosZ) * tick - camera.originZ()))
                    .rotateY((float) Math.toRadians(180 - body)).scale(-1, -1, 1).translate(0, -1.5078125f, 0);
            for (int i = 0; i < parts.length; i++) {
                var part = parts[i];
                meshes[i] = cache.modelGeometry(part, SCALE);
                poses[i].set(root).translate(part.rotationPointX * SCALE, part.rotationPointY * SCALE,
                        part.rotationPointZ * SCALE).rotateZYX(part.rotateAngleZ, part.rotateAngleY, part.rotateAngleX);
            }
            pigVisible = p.isInRangeToRender3d(camera.renderX(), camera.renderY(), camera.renderZ())
                    && renderer.isEntityVisible(p) && (p.ignoreFrustumCheck || inView(renderer, p.boundingBox));
            pigTexture = texture(PIG);
            pig = p;
            break;
        }
        for (Object owner : world.loadedTileEntityList) {
            if (!(owner instanceof TileEntityChest c) || c.getClass() != TileEntityChest.class || c.isInvalid()
                    || !c.adjacentChestChecked || c.adjacentChestXNeg != null || c.adjacentChestXPos != null
                    || c.adjacentChestZNeg != null || c.adjacentChestZPos != null || c.getBlockType() != Blocks.chest) continue;
            int facing = c.getBlockMetadata();
            if (facing < 2 || facing > 5) continue;
            int angle = switch (facing) { case 2 -> 180; case 3 -> 0; case 4 -> 90; default -> -90; };
            chestPose.translation(c.xCoord - camera.originX() + 0.5f, c.yCoord + 0.5f, c.zCoord - camera.originZ() + 0.5f)
                    .scale(1, -1, -1).rotateY((float) Math.toRadians(angle)).translate(-0.5f, -0.5f, -0.5f);
            lid = lidRotation(c.prevLidAngle, c.lidAngle, tick);
            baseMesh = cache.modelGeometry(box.chestBelow, SCALE);
            lidMesh = cache.modelGeometry(box.chestLid, SCALE);
            knobMesh = cache.modelGeometry(box.chestKnob, SCALE);
            var tiles = renderer.blockEntityIterator();
            while (tiles.hasNext()) {
                if (tiles.next() == c) {
                    listed = true;
                    break;
                }
            }
            chestVisible = listed && inView(renderer, c.getRenderBoundingBox())
                    && c.getDistanceFrom(camera.renderX(), camera.renderY(), camera.renderZ()) < c.getMaxRenderDistanceSquared();
            chestTexture = texture(CHEST);
            chest = c;
            break;
        }
    }

    // Reuse only the identity and texture approval. Geometry and poses come from this frame.
    boolean stage(World world, Object viewer, WorldEntityCapture entities, ChestScene chests, SceneCamera camera) {
        for (Object tile : world.loadedTileEntityList) {
            if (tile == chest) continue;
            if (machines == null || !machines.terrainOnly(world, tile)) return false;
            machineScene = true;
        }
        if (pig == null && chest == null && !machineScene) return false;
        for (Object other : world.loadedEntityList) {
            if (other != viewer && other != pig) return false;
        }
        if (pig != null && (!pigLayer.ready() || !pigVisible || pig != verifiedPig.get() || pigTexture != verifiedPigTexture
                || pig.hurtTime != 0 || pig.isBurning() || !pig.getActivePotionEffects().isEmpty()
                || pig.riddenByEntity != null || pig.ticksExisted == 0)) return false;
        if (chest != null && (!chestLayer.ready() || !chestVisible || chest != verifiedChest.get() || chestTexture != verifiedChestTexture
                || world.getTileEntity(chest.xCoord, chest.yCoord, chest.zCoord) != chest)) return false;
        boolean complete = false;
        try {
            if (pig != null) {
                for (int i = 0; i < parts.length; i++) {
                    if (meshes[i] == null || !entities.captureEarlyPigPart(pig, pigTexture, meshes[i], poses[i], camera)) {
                        return false;
                    }
                }
            }
            if (chest != null) {
                box.chestLid.rotateAngleX = lid;
                if (!chests.capture(chest, box, chestTexture, chestPose, camera.originX(), camera.originZ())) return false;
            }
            complete = true;
            return true;
        } finally {
            if (!complete) {
                entities.discardCapture();
                chests.discardCapture();
            }
        }
    }

    boolean machineScene() { return machineScene; }

    boolean published(int entityParts, int chestParts) {
        return completePublication(pig != null, chest != null, entityParts, chestParts);
    }

    static boolean completePublication(boolean hasPig, boolean hasChest, int entityParts, int chestParts) {
        return entityParts == (hasPig ? 6 : 0) && chestParts == (hasChest ? 3 : 0);
    }

    boolean owns(Object owner) {
        return owner != null && (owner == pig || owner == chest);
    }

    void clearLayers() {
        pigLayer.approve(false);
        chestLayer.approve(false);
    }

    void invalidate() {
        verifiedPig.clear();
        verifiedChest.clear();
    }

    static float yaw(float previous, float current, float tick) {
        return previous + MathHelper.wrapAngleTo180_float(current - previous) * tick;
    }

    static float lidRotation(float previous, float current, float tick) {
        float closed = 1 - (previous + (current - previous) * tick);
        return -(1 - closed * closed * closed) * (float) Math.PI / 2;
    }

    void observe(Object owner, Matrix4fc pose, CapturedEntityGeometry geometry, int id, EntitySurface state) {
        if (pig == null || owner != pig) return;
        draws++;
        pigMaterial &= id == pigTexture && !state.blended() && state.alphaReference() == 26;
        for (int i = 0; i < poses.length; i++) {
            if ((matches & (1 << i)) == 0 && geometry.equals(meshes[i])
                    && poses[i].equals(pose, EPSILON)) {
                matches |= 1 << i;
                return;
            }
        }
    }

    void observeChest(Object owner, Matrix4fc pose, ModelChest actual, WorldEntityCapture cache, int id) {
        if (chest == null || chest != owner) return;
        chestDraws++;
        chestMaterial &= id == chestTexture;
        chestMatch = chestPose.equals(pose, EPSILON) && Math.abs(actual.chestLid.rotateAngleX - lid) <= EPSILON
                && baseMesh != null && baseMesh.equals(cache.modelGeometry(actual.chestBelow, SCALE))
                && lidMesh != null && lidMesh.equals(cache.modelGeometry(actual.chestLid, SCALE))
                && knobMesh != null && knobMesh.equals(cache.modelGeometry(actual.chestKnob, SCALE));
    }

    void finish() {
        invalidate();
        clearLayers();
        if (pig == null && chest == null) return;
        if (pig != null) {
            boolean exact = draws == poses.length && matches == (1 << poses.length) - 1;
            pigs.record(pigVisible, draws, exact, pigTexture > 0, pigMaterial);
            if (pigVisible && exact && pigTexture > 0 && pigMaterial) {
                pigLayer.approve(true);
                verifiedPig = new WeakReference<>(pig);
                verifiedPigTexture = pigTexture;
            }
        }
        if (chest != null) {
            if (!listed) {
                unlisted++;
                if (chestDraws != 0) unlistedDraws++;
            }
            boolean exact = chestDraws == 1 && chestMatch;
            chests.record(chestVisible, chestDraws, exact, chestTexture > 0, chestMaterial);
            if (chestVisible && exact && chestTexture > 0 && chestMaterial) {
                chestLayer.approve(true);
                verifiedChest = new WeakReference<>(chest);
                verifiedChestTexture = chestTexture;
            }
        }
        if (++frames % 120 == 0) {
            RemixClient.LOG.info("Early pose probe pig={} chest={} unlisted={} unlistedDraws={} dispatched={} unresolved={}",
                    pigs, chests, unlisted, unlistedDraws, dispatched, unresolved);
        }
        reset();
    }
}
