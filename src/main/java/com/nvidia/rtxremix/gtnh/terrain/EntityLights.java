package com.nvidia.rtxremix.gtnh.terrain;

import com.gtnewhorizons.angelica.dynamiclights.DynamicLights;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoSphereEXT;
import com.nvidia.rtxremix.core.RemixLightStore;
import com.nvidia.rtxremix.core.RetainedLightRegistry;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.mixin.LightningBoltAccessor;
import net.minecraft.block.Block;
import net.minecraft.block.BlockTorch;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.effect.EntityLightningBolt;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.item.EntityMinecartFurnace;
import net.minecraft.entity.monster.EntityBlaze;
import net.minecraft.entity.projectile.EntityFireball;
import net.minecraft.entity.projectile.EntityWitherSkull;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MathHelper;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** Collects client-side emitters for the current native submission. */
final class EntityLights {
    private static final int MAX_ENTITY_LIGHTS = 64;
    private static final double ENTITY_RANGE_SQUARED = 48 * 48;
    private static final double EFFECT_RANGE_SQUARED = 192 * 192;
    private static final int MAX_EXPLOSIONS = 16;
    private static final int FLASH_TICKS = 4;
    private static final Spectrum FLAME = new Spectrum(BlockLightColor.WARM, 0.20f, 350f);
    private static final Spectrum BLAZE = new Spectrum(BlockLightColor.WARM, 0.18f, 160f);
    private static final Spectrum FURNACE = new Spectrum(BlockLightColor.WARM, 0.15f, 240f);
    private static final Spectrum LIGHTNING = new Spectrum(BlockLightColor.fromSrgb(0xc9d8ff), 3.5f, 1400f);
    private static final Comparator<Candidate> NEAREST = Comparator.comparingDouble(Candidate::distanceSquared)
            .thenComparingInt(candidate -> candidate.key().entityId());

    private final RetainedLightRegistry<Object, Placement> active;
    private final Map<Object, Placement> selected = new HashMap<>();
    private final ArrayList<Candidate> candidates = new ArrayList<>();
    private final ArrayDeque<Flash> flashes = new ArrayDeque<>();
    private boolean angelicaItemLights = RemixClient.angelicaLoaded();

    EntityLights(RemixLightStore lights) {
        active = lights.registry(Placement::describe);
    }

    void draw(Minecraft game, SceneCamera camera, float tickDelta, AtlasMaterials atlas) {
        var world = game.theWorld;
        selected.clear();
        candidates.clear();
        if (game.thePlayer != null) collect(game.thePlayer, game, camera, tickDelta, atlas);
        for (Object entry : world.loadedEntityList) {
            if (entry instanceof Entity entity && entity != game.thePlayer) {
                collect(entity, game, camera, tickDelta, atlas);
            }
        }
        if (candidates.size() > MAX_ENTITY_LIGHTS) candidates.sort(NEAREST);
        for (int i = 0; i < Math.min(MAX_ENTITY_LIGHTS, candidates.size()); i++) {
            var candidate = candidates.get(i);
            selected.put(candidate.key(), candidate.placement());
        }
        for (Object entry : world.weatherEffects) {
            if (entry instanceof EntityLightningBolt bolt && !bolt.isDead
                    && ((LightningBoltAccessor) bolt).rtxremix$getLightningState() >= 0) {
                var position = new Point(bolt.posX, bolt.posY + 12, bolt.posZ);
                if (position.distanceSquared(camera) <= EFFECT_RANGE_SQUARED) {
                    selected.put(new Key(bolt.getEntityId(), Slot.LIGHTNING), place(position, LIGHTNING, camera, 1f));
                }
            }
        }
        for (Iterator<Flash> iterator = flashes.iterator(); iterator.hasNext();) {
            var flash = iterator.next();
            double age = world.getTotalWorldTime() - flash.tick() + (double) tickDelta;
            if (flash.world() != world || age >= FLASH_TICKS) {
                iterator.remove();
            } else if (flash.position().distanceSquared(camera) <= EFFECT_RANGE_SQUARED) {
                float fade = 1f - (float) Math.max(0, age) / FLASH_TICKS;
                var spectrum = new Spectrum(BlockLightColor.WARM, 0.20f * flash.strength(), 600f * fade * fade);
                selected.put(flash, place(flash.position(), spectrum, camera, 0.25f));
            }
        }
        if (selected.isEmpty() && active.size() == 0) return;
        active.reconcile(selected);
        active.drawAll();
    }

    private void collect(Entity entity, Minecraft game, SceneCamera camera, float tickDelta, AtlasMaterials atlas) {
        if (entity.isDead || entity.worldObj != game.theWorld) return;
        double bx = interpolate(entity.lastTickPosX, entity.posX, tickDelta);
        double by = interpolate(entity.lastTickPosY, entity.posY, tickDelta) + entity.boundingBox.minY - entity.posY;
        double bz = interpolate(entity.lastTickPosZ, entity.posZ, tickDelta);
        double dx = bx - camera.eyeX(), dy = by - camera.eyeY(), dz = bz - camera.eyeZ();
        double distance = dx * dx + dy * dy + dz * dz;
        if (distance > ENTITY_RANGE_SQUARED) return;

        Point base = null;
        if (entity instanceof EntityLivingBase living) {
            var held = itemLight(living.getHeldItem(), atlas);
            if (held != null) {
                var key = new Key(entity.getEntityId(), Slot.HELD);
                boolean firstPerson = living == game.thePlayer && living == game.renderViewEntity
                        && game.gameSettings.thirdPersonView == 0;
                if (!firstPerson) base = new Point(bx, by, bz);
                var point = firstPerson ? firstPersonHand(game.theWorld, camera, held.radius())
                        : worldHand(living, base, tickDelta);
                var placement = place(point, held, camera, firstPerson ? 0f : 0.3f);
                if (entity == game.thePlayer) selected.put(key, placement);
                else candidates.add(new Candidate(key, placement, distance));
            }
        }

        Spectrum body = null;
        double height = entity.height * 0.62;
        if (entity instanceof EntityItem item) {
            body = itemLight(item.getEntityItem(), atlas);
            height = MathHelper.sin((item.age + tickDelta) / 10f + item.hoverStart) * 0.1 + 0.2;
        } else if (entity instanceof EntityBlaze) {
            body = entity.isBurning() ? FLAME : BLAZE;
        } else if (entity instanceof EntityFireball && !(entity instanceof EntityWitherSkull)) {
            body = FLAME;
        } else if (entity instanceof EntityMinecartFurnace cart
                && ((FurnaceMinecartPower) cart).rtxremix$isPowered()) {
            body = FURNACE;
            height = entity.height + 0.12;
        }
        if (body == null && entity.isBurning()) body = FLAME;
        if (body != null) {
            var key = new Key(entity.getEntityId(), Slot.ENTITY);
            var point = new Point(bx, by + height, bz);
            candidates.add(new Candidate(key, place(point, body, camera, 0.3f), distance));
        }
    }

    private Spectrum itemLight(ItemStack stack, AtlasMaterials atlas) {
        if (stack == null || stack.stackSize <= 0 || stack.getItem() == null) return null;
        var item = stack.getItem();
        if (item == Items.lava_bucket) return new Spectrum(BlockLightColor.WARM, 0.18f, 375f);
        if (item == Items.glowstone_dust) {
            return new Spectrum(BlockLightColor.fromSrgb(0xffcc70), 0.13f, 225f);
        }
        var block = Block.getBlockFromItem(item);
        int level = itemLuminance(stack, block);
        BlockLightColor color = null;
        if (block != Blocks.air) {
            int meta = item.getMetadata(stack.getItemDamage());
            var kind = ModLampColors.kind(block);
            if (kind == ModLampColors.Kind.GREEN_SCREEN || kind == ModLampColors.Kind.COLORED_REDSTONE) {
                int tint = block.getRenderColor(meta & 15);
                if ((tint & 0xffffff) == 0) return null;
                color = BlockLightColor.fromSrgb(tint);
                if (level <= 0 && !angelicaItemLights && kind == ModLampColors.Kind.GREEN_SCREEN) {
                    level = Math.round((((tint >>> 16) & 255) + ((tint >>> 8) & 255) + (tint & 255)) / 51f);
                }
            } else if (block == Blocks.torch) {
                color = BlockLightColor.WARM;
            } else if (block == Blocks.redstone_torch) {
                color = BlockLightColor.REDSTONE;
            }
            if (level > 0 && color == null && atlas != null) color = atlas.lightColor(block, meta);
        }
        if (level <= 0) return null;
        boolean torch = block instanceof BlockTorch;
        return new Spectrum(color == null ? BlockLightColor.NEUTRAL : color, torch ? 0.08f : 0.18f,
                Math.min(level, 15) * (torch ? 112.5f : 25f));
    }

    private int itemLuminance(ItemStack stack, Block block) {
        if (angelicaItemLights) {
            try {
                // This only evaluates the item and its metadata. It does not register a host light.
                return DynamicLights.getLuminanceFromItemStack(stack);
            } catch (LinkageError unavailable) {
                angelicaItemLights = false;
            }
        }
        return block.getLightValue();
    }

    private static Point firstPersonHand(World world, SceneCamera camera, float radius) {
        var view = camera.parameters();
        double dx = view.forward.x * 0.43 + view.right.x * 0.23 - view.up.x * 0.17;
        double dy = view.forward.y * 0.43 + view.right.y * 0.23 - view.up.y * 0.17;
        double dz = view.forward.z * 0.43 + view.right.z * 0.23 - view.up.z * 0.17;
        var eye = Vec3.createVectorHelper(camera.eyeX(), camera.eyeY(), camera.eyeZ());
        var end = eye.addVector(dx, dy, dz);
        var hit = world.func_147447_a(eye, end, false, true, false);
        double scale = hit == null ? 1 : Math.max(0, (hit.hitVec.distanceTo(
                Vec3.createVectorHelper(camera.eyeX(), camera.eyeY(), camera.eyeZ())) - radius)
                / Math.sqrt(dx * dx + dy * dy + dz * dz));
        return new Point(camera.eyeX() + dx * scale, camera.eyeY() + dy * scale, camera.eyeZ() + dz * scale);
    }

    private static Point worldHand(EntityLivingBase entity, Point base, float tickDelta) {
        float yawChange = MathHelper.wrapAngleTo180_float(entity.renderYawOffset - entity.prevRenderYawOffset);
        double yaw = Math.toRadians(entity.prevRenderYawOffset + yawChange * tickDelta);
        double sin = Math.sin(yaw);
        double cos = Math.cos(yaw);
        double side = entity.width * 0.53;
        return new Point(base.x() - cos * side - sin * 0.25, base.y() + entity.height * 0.65,
                base.z() - sin * side + cos * 0.25);
    }

    void explosion(World world, double x, double y, double z, float strength) {
        if (!Float.isFinite(strength) || strength <= 0 || !Double.isFinite(x)
                || !Double.isFinite(y) || !Double.isFinite(z)) return;
        if (flashes.size() == MAX_EXPLOSIONS) flashes.removeFirst();
        flashes.addLast(new Flash(world, world.getTotalWorldTime(), new Point(x, y + 0.45, z),
                Math.min(8f, strength)));
    }

    void reset() {
        // The scene clears native assets before calling TerrainScene.resetHostState.
        selected.clear();
        candidates.clear();
        flashes.clear();
    }

    int activeCount() { return active.size(); }

    private static Placement place(Point point, Spectrum spectrum, SceneCamera camera, float volume) {
        return new Placement((float) (point.x() - camera.originX()), (float) point.y(),
                (float) (point.z() - camera.originZ()), spectrum, volume);
    }

    private static double interpolate(double previous, double current, float fraction) {
        return previous + (current - previous) * fraction;
    }

    private enum Slot { HELD, ENTITY, LIGHTNING }
    private record Key(int entityId, Slot slot) {}
    private record Candidate(Key key, Placement placement, double distanceSquared) {}
    private record Flash(World world, long tick, Point position, float strength) {}
    private record Spectrum(BlockLightColor color, float radius, float radiance) {}
    private record Point(double x, double y, double z) {
        double distanceSquared(SceneCamera camera) {
            double dx = x - camera.eyeX(), dy = y - camera.eyeY(), dz = z - camera.eyeZ();
            return dx * dx + dy * dy + dz * dz;
        }
    }

    private record Placement(float x, float y, float z, Spectrum spectrum, float volume) {
        LightInfo describe() {
            var color = spectrum.color();
            float radiance = spectrum.radiance();
            return LightInfo.builder().radiance(radiance * color.red(), radiance * color.green(), radiance * color.blue())
                    .sphereExt(LightInfoSphereEXT.builder().position(x, y, z).radius(spectrum.radius())
                            .volumetricRadianceScale(volume).build())
                    .build();
        }
    }
}
