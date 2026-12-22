/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Modified for Almighty, 2026-12-22: relocated and changed by scripts/sync_baritone.py from upstream commit
 * 5bb372eff0cf0da68f7c29f3917ed8d4828e5288.
 */

package ua.zentix.almighty.engine.utils;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/**
 * @author Brady
 * @since 11/5/2019
 */
@SuppressWarnings({"cast", "deprecation", "fallthrough", "overloads", "rawtypes", "removal", "static", "try", "unchecked"})
public final class BlockStateInterfaceAccessWrapper implements BlockGetter {

    private final BlockStateInterface bsi;

    BlockStateInterfaceAccessWrapper(BlockStateInterface bsi) {
        this.bsi = bsi;
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return null;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        // BlockStateInterface#get0(BlockPos) btfo!
        return this.bsi.get0(pos.getX(), pos.getY(), pos.getZ());
    }

    @Override
    public FluidState getFluidState(BlockPos blockPos) {
        return getBlockState(blockPos).getFluidState();
    }

    @Override
    public int getHeight() {
        return bsi.world.getHeight();
    }

    @Override
    //? if >=26.1 {
    /*public int getMinY() {
    *///?} else {
    public int getMinBuildHeight() {
    //?}
        return ua.zentix.almighty.platform.Mc.minBuildHeight(bsi.world);
    }

}
