/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

public final class PoseMatrices {
    public static Matrix4f of(PoseStack poseStack) {
        return poseStack.last().pose();
    }

    public static void set(PoseStack poseStack, Matrix4f matrix) {
        poseStack.last().pose().set(matrix);
    }

    public static Matrix3f normal(PoseStack poseStack) {
        return poseStack.last().normal();
    }

    public static void setNormal(PoseStack poseStack, Matrix3f normal) {
        poseStack.last().normal().set(normal);
    }

    public static void mulPoseMatrix(PoseStack poseStack, Matrix4f matrix) {
        poseStack.last().pose().mul(matrix);
    }

    /**
     * Scales GUI coordinates without changing depth or item lighting normals.
     * PoseStack.scale(x, y, 1) also rescales normals, which changes the brightness
     * of GUI items when zooming. Layout scaling is not a 3D model transform.
     */
    public static void scale2D(PoseStack poseStack, float x, float y) {
        poseStack.last().pose().scale(x, y, 1.0F);
    }

    public static void mulPose(PoseStack poseStack, Quaternionf quaternion) {
        poseStack.mulPose(quaternion);
    }
}
