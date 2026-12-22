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

package ua.zentix.almighty.engine.utils.accessor;

// every blockstate carries its own pathing flags (see PrecomputedData) so we don't have to
// ask the registry's hash map who it is a few times per block read
@SuppressWarnings({"cast", "deprecation", "fallthrough", "overloads", "rawtypes", "removal", "static", "try", "unchecked"})
public interface IBlockStateFlags {

    int baritone$getPathingFlags();

    void baritone$setPathingFlags(int flags);
}
