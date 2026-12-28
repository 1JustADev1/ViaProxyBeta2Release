/*
 * This file is part of ViaProxyBeta2Release - https://github.com/ViaVersionAddons/ViaProxyBeta2Release
 * Copyright (C) 2024-2026 RK_01/RaphiMC and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package net.raphimc.b2rplugin.mixins;

import com.github.dirtpowered.betatorelease.data.chunk.Block;
import com.github.dirtpowered.betatorelease.data.chunk.BlockStorage;
import net.raphimc.b2rplugin.world.BlockCachePolicy;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Keeps the 128-block cache bounded and clears stale door data. */
@Mixin(BlockStorage.class)
public abstract class MixinBlockStorage {

    @Inject(method = "setBlockAt(IIIII)V", at = @At("HEAD"), cancellable = true)
    private void guardWrite(final int x, final int y, final int z, final int blockId, final int data, final CallbackInfo ci) {
        if (y < 0 || y >= 128) {
            ci.cancel();
        } else if (blockId != 0 && !BlockCachePolicy.isCacheable(blockId)) {
            // Beta2Release only caches special blocks. A non-cached replacement
            // must clear an earlier door instead of leaving stale state behind.
            ((BlockStorage) (Object) this).setBlockAt(x, y, z, 0, 0);
            ci.cancel();
        }
    }

    @Inject(method = "getBlockAt(III)Lcom/github/dirtpowered/betatorelease/data/chunk/Block;", at = @At("HEAD"), cancellable = true)
    private void guardRead(final int x, final int y, final int z, final CallbackInfoReturnable<Block> cir) {
        if (y < 0 || y >= 128) {
            cir.setReturnValue(new Block(x, y, z, 0, 0));
        }
    }

}
