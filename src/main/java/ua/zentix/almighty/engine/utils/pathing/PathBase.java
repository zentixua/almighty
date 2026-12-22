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

package ua.zentix.almighty.engine.utils.pathing;

import ua.zentix.almighty.engine.Baritone;
import ua.zentix.almighty.engine.api.BaritoneAPI;
import ua.zentix.almighty.engine.api.pathing.calc.IPath;
import ua.zentix.almighty.engine.api.pathing.goals.Goal;
import ua.zentix.almighty.engine.pathing.path.CutoffPath;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import net.minecraft.core.BlockPos;

@SuppressWarnings({"cast", "deprecation", "fallthrough", "overloads", "rawtypes", "removal", "static", "try", "unchecked"})
public abstract class PathBase implements IPath {

    @Override
    public PathBase cutoffAtLoadedChunks(Object bsi0) { // <-- cursed cursed cursed
        if (!Baritone.settings().cutoffAtLoadBoundary.value) {
            return this;
        }
        BlockStateInterface bsi = (BlockStateInterface) bsi0;
        for (int i = 0; i < positions().size(); i++) {
            BlockPos pos = positions().get(i);
            if (!bsi.worldContainsLoadedChunk(pos.getX(), pos.getZ())) {
                return new CutoffPath(this, i);
            }
        }
        return this;
    }

    @Override
    public PathBase staticCutoff(Goal destination) {
        int min = BaritoneAPI.getSettings().pathCutoffMinimumLength.value;
        if (length() < min) {
            return this;
        }
        if (destination == null || destination.isInGoal(getDest())) {
            return this;
        }
        double factor = BaritoneAPI.getSettings().pathCutoffFactor.value;
        int newLength = (int) ((length() - min) * factor) + min - 1;
        return new CutoffPath(this, newLength);
    }
}
