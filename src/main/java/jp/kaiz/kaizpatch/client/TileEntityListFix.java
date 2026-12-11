package jp.kaiz.kaizpatch.client;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderGlobal;

import java.util.ArrayList;
import java.util.Collection;

/**
 * 画面に描く装置 (TileEntity) の一覧を、消すものが無いときは何もしない一覧に差し替える。
 * <p>
 * 地形を 16x16x16 ごとに描き直すたび、そこから消えた装置を一覧から消す処理 (removeAll) が呼ばれる。
 * 消えたものが無くても (ほとんどがそう) 一覧を頭から全部なめるので、RTM の装置が数千ある所では、
 * 描き直し 1 回ごとに数千回の照合が起き、地形の描き直しが進まず FPS が落ちていた (OptiFine の裏の描き直し係も同じ)。
 * 中身と並びは ArrayList のまま変えない。
 * <p>
 * 地形の描き係は作られるときに一覧を受け取って持ち続けるので、差し替えはワールドに入る前 (タイトル画面) にだけ行う。
 * 比べるためのスイッチ: -Dkaizpatch.fastTileEntityList=false
 */
@SideOnly(Side.CLIENT)
public final class TileEntityListFix {
    private static final boolean ENABLED = !"false".equals(System.getProperty("kaizpatch.fastTileEntityList"));

    private TileEntityListFix() {
    }

    public static final class SkipEmptyRemoveList extends ArrayList<Object> {
        public SkipEmptyRemoveList(Collection<?> c) {
            super(c);
        }

        @Override
        public boolean removeAll(Collection<?> c) {
            if (c.isEmpty()) {
                return false;
            }
            return super.removeAll(c);
        }
    }

    /** クライアントの tick ごとに呼ぶ (ワールドに入っていない間だけ働く) */
    public static void check(Minecraft mc) {
        if (!ENABLED || mc.theWorld != null) {
            return;
        }
        RenderGlobal rg = mc.renderGlobal;
        if (rg == null || rg.tileEntities instanceof SkipEmptyRemoveList) {
            return;
        }
        rg.tileEntities = new SkipEmptyRemoveList(rg.tileEntities);
    }
}
